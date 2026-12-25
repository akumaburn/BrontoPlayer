package com.aemake.brontoplayer.data.repository

import android.content.Context
import android.net.Uri
import android.util.Log
import androidx.core.net.toUri
import androidx.documentfile.provider.DocumentFile
import androidx.room.withTransaction
import com.aemake.brontoplayer.data.db.BookEntity
import com.aemake.brontoplayer.data.db.BrontoDatabase
import com.aemake.brontoplayer.data.db.ChapterEntity
import com.aemake.brontoplayer.data.io.UriSeekableSource
import com.aemake.brontoplayer.m4b.M4bMetadata
import com.aemake.brontoplayer.m4b.Mp4ChapterParser
import kotlinx.coroutines.CancellationException
import java.io.File
import java.io.IOException
import kotlin.math.abs

data class ImportFailure(val fileName: String, val reason: String)

/** Outcome of an import batch, surfaced to the UI. */
data class ImportResult(
    val imported: Int = 0,
    /** Books already in the library whose file access was re-established. */
    val restored: Int = 0,
    val skipped: Int = 0,
    val failures: List<ImportFailure> = emptyList(),
)

/** Adds audiobook files to the library. Not safe for concurrent use; callers serialize imports. */
internal class BookImporter(
    private val context: Context,
    private val db: BrontoDatabase,
    private val grants: UriGrants,
    private val covers: CoverStore,
) {
    private val bookDao = db.bookDao()
    private val chapterDao = db.chapterDao()

    private enum class Outcome { IMPORTED, RESTORED, SKIPPED }

    private class Candidate(val uri: Uri, val name: String)

    /** Imports individually picked documents, persisting read access to each. */
    suspend fun importDocuments(uris: List<Uri>): ImportResult {
        val grantsBefore = grants.held()
        val candidates = uris.map { Candidate(it, displayName(it)) }
        return importAll(candidates, grantsBefore) { candidate ->
            if (!grants.persist(candidate.uri) && candidate.uri !in grantsBefore) {
                throw IOException("Its app doesn't allow lasting access. Copy it to the device first")
            }
        }
    }

    /** Scans a picked folder (tree) for audiobook files and imports them. */
    suspend fun importFolder(treeUri: Uri): ImportResult {
        val grantsBefore = grants.held()
        val candidates = try {
            if (!grants.persist(treeUri) && treeUri !in grantsBefore) {
                throw IOException("Its app doesn't allow lasting access")
            }
            val tree = DocumentFile.fromTreeUri(context, treeUri) ?: throw IOException("Could not open folder")
            findAudiobooks(tree)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "Could not scan folder", e)
            return ImportResult(failures = listOf(ImportFailure(displayName(treeUri), reasonFor(e))))
        }
        return importAll(candidates, grantsBefore) {}
    }

    private suspend fun importAll(
        candidates: List<Candidate>,
        grantsBefore: List<Uri>,
        prepare: (Candidate) -> Unit,
    ): ImportResult {
        val libraryIds = bookDao.getAllIds().groupBy { UriGrants.documentKey(it.toUri()) }
        val outcomes = mutableListOf<Outcome>()
        val failures = mutableListOf<ImportFailure>()
        for (candidate in candidates.distinctBy { UriGrants.documentKey(it.uri) }) {
            try {
                prepare(candidate)
                val existingIds = libraryIds[UriGrants.documentKey(candidate.uri)].orEmpty()
                outcomes += reconnect(existingIds, candidate, grantsBefore)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "Import failed", e)
                failures += ImportFailure(candidate.name, reasonFor(e))
                // A book stored under this address must not start playing a file that was refused.
                if (candidate.uri in grants.held() && candidate.uri !in grantsBefore) grants.release(candidate.uri)
            }
        }
        return ImportResult(
            imported = outcomes.count { it == Outcome.IMPORTED },
            restored = outcomes.count { it == Outcome.RESTORED },
            skipped = outcomes.count { it == Outcome.SKIPPED },
            failures = failures,
        )
    }

    private suspend fun importNew(candidate: Candidate): Outcome {
        val id = candidate.uri.toString()
        val meta = parse(candidate.uri)
        val book = describe(
            BookEntity(
                id = id,
                title = "",
                author = null,
                narrator = null,
                album = null,
                durationMs = 0L,
                coverPath = null,
                chapterSource = "",
                chapterCount = 0,
                addedAt = System.currentTimeMillis(),
            ),
            meta,
            candidate.name,
        )
        val inserted = db.withTransaction {
            val isNew = bookDao.insert(book) != -1L
            if (isNew) chapterDao.insertAll(chaptersFor(book, meta))
            isNew
        }
        return if (inserted) Outcome.IMPORTED else Outcome.SKIPPED
    }

    /**
     * Handles a document the library already has as [ids]. Books whose own URI is no longer
     * accessible (as after restoring a backup) are re-pointed at [candidate], and missing content
     * is rebuilt. Several books for one document are merged into one.
     */
    private suspend fun reconnect(ids: List<String>, candidate: Candidate, grantsBefore: List<Uri>): Outcome {
        val books = ids.mapNotNull { bookDao.getById(it) }
        if (books.isEmpty()) return importNew(candidate)
        val (reachable, stale) = books.partition { book ->
            grantsBefore.any { UriGrants.covers(it, book.id.toUri()) }
        }
        val kept = reachable.firstOrNull { isDamaged(it) } ?: reachable.firstOrNull()
        val keptDamaged = kept != null && isDamaged(kept)
        if (stale.isEmpty() && !keptDamaged) return Outcome.SKIPPED

        val meta = parse(candidate.uri)
        val (same, different) = stale.partition { isSameBook(it, meta, candidate.name) }
        val conflict = when {
            kept == null -> different.firstOrNull()
            keptDamaged && !isSameBook(kept, meta, candidate.name) -> kept
            else -> null
        }
        if (conflict != null) {
            throw IOException("It takes the place of a different book, \"${conflict.title}\". Remove that one first")
        }
        if (same.isEmpty() && !keptDamaged) return Outcome.SKIPPED
        merge(listOfNotNull(kept) + same, kept?.id ?: candidate.uri.toString(), meta, candidate.name)
        return Outcome.RESTORED
    }

    /**
     * Replaces [books], which all describe one file, by a single book called [id]. It keeps the most
     * recent progress and every bookmark; its content is rebuilt from [meta] if damaged.
     */
    private suspend fun merge(books: List<BookEntity>, id: String, meta: M4bMetadata, fileName: String) {
        val latest = books.maxBy { it.lastPlayedAt }
        val content = books.firstOrNull { it.id == id } ?: latest
        val rebuild = isDamaged(content)
        val merged = content.copy(
            id = id,
            positionMs = latest.positionMs,
            currentChapterIndex = latest.currentChapterIndex,
            speed = latest.speed,
            finished = latest.finished,
            lastPlayedAt = latest.lastPlayedAt,
            addedAt = books.minOf { it.addedAt },
        ).let { if (rebuild) describe(it, meta, fileName) else it }

        db.withTransaction {
            if (bookDao.insert(merged) == -1L) bookDao.update(merged)
            if (rebuild) {
                chapterDao.deleteForBook(id)
                chapterDao.insertAll(chaptersFor(merged, meta))
            } else if (content.id != id) {
                chapterDao.moveToBook(content.id, id)
            }
            books.filter { it.id != id }.forEach {
                db.bookmarkDao().moveToBook(it.id, id)
                bookDao.deleteById(it.id)
            }
        }
        books.mapNotNull { it.coverPath }.filter { it != merged.coverPath }.forEach(covers::delete)
    }

    private suspend fun isDamaged(book: BookEntity): Boolean =
        book.coverPath?.let { !File(it).exists() } == true || chapterDao.getForBook(book.id).isEmpty()

    /**
     * Whether the file described by [meta] holds [book]. Some providers identify documents by row
     * numbers, which stand for other files on another device. Stored values are compared loosely:
     * the title may come from the file name, and the duration may have been extended in playback.
     */
    private suspend fun isSameBook(book: BookEntity, meta: M4bMetadata, fileName: String): Boolean {
        val starts = chapterDao.getForBook(book.id).map { it.startMs }
        if (starts.size > 1 && starts == meta.chapters.map { it.startMs }) return true
        if (book.title != titleOf(meta, fileName)) return false
        val excess = book.durationMs - meta.durationMs
        return book.durationMs <= 0L || meta.durationMs <= 0L ||
            abs(excess) <= DURATION_TOLERANCE_MS || (excess > 0L && book.author == meta.author)
    }

    private fun parse(uri: Uri): M4bMetadata =
        UriSeekableSource.open(context.contentResolver, uri).use(Mp4ChapterParser::parse)

    /** Copies the file's own metadata onto [book], keeping the listener's progress and choices. */
    private fun describe(book: BookEntity, meta: M4bMetadata, fileName: String): BookEntity = book.copy(
        title = titleOf(meta, fileName),
        author = meta.author,
        narrator = meta.narrator,
        album = meta.album,
        durationMs = meta.durationMs,
        coverPath = meta.coverArt?.let { covers.save(it.bytes) },
        chapterSource = meta.chapterSource.name,
        chapterCount = meta.chapters.size,
    )

    private fun titleOf(meta: M4bMetadata, fileName: String): String =
        meta.title?.takeIf { it.isNotBlank() } ?: stripExtension(fileName)

    private fun chaptersFor(book: BookEntity, meta: M4bMetadata): List<ChapterEntity> =
        if (meta.chapters.isEmpty()) {
            listOf(ChapterEntity(bookId = book.id, index = 0, title = book.title, startMs = 0L, endMs = book.durationMs))
        } else {
            meta.chapters.map {
                ChapterEntity(bookId = book.id, index = it.index, title = it.title, startMs = it.startMs, endMs = it.endMs)
            }
        }

    private fun findAudiobooks(dir: DocumentFile): List<Candidate> = dir.listFiles().flatMap { child ->
        val name = child.name
        when {
            child.isDirectory -> findAudiobooks(child)
            child.isFile && isAudiobookFile(name, child.type) -> listOf(Candidate(child.uri, name ?: child.uri.toString()))
            else -> emptyList()
        }
    }

    private fun displayName(uri: Uri): String =
        runCatching { DocumentFile.fromSingleUri(context, uri)?.name }.getOrNull()
            ?: uri.lastPathSegment?.substringAfterLast('/')
            ?: uri.toString()

    private fun reasonFor(e: Exception): String = e.message ?: e.javaClass.simpleName

    private fun stripExtension(name: String): String = name.substringBeforeLast('.', name).ifBlank { name }

    companion object {
        private const val TAG = "BookImporter"
        private const val DURATION_TOLERANCE_MS = 2_000L
        private val EXTENSIONS = setOf("m4b", "m4a", "mp4")
        private val MIME_TYPES = setOf("audio/mp4", "audio/m4b", "audio/x-m4b", "audio/m4a", "audio/x-m4a")

        /** Whether a scanned file is an MP4-family audiobook, the only container the parser reads. */
        internal fun isAudiobookFile(name: String?, mimeType: String?): Boolean =
            name?.substringAfterLast('.', "")?.lowercase() in EXTENSIONS || mimeType?.lowercase() in MIME_TYPES
    }
}
