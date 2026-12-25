package com.aemake.brontoplayer.data.repository

import android.content.Context
import android.net.Uri
import androidx.room.withTransaction
import com.aemake.brontoplayer.data.db.BookEntity
import com.aemake.brontoplayer.data.db.BookmarkEntity
import com.aemake.brontoplayer.data.db.BrontoDatabase
import com.aemake.brontoplayer.data.db.ChapterEntity
import com.aemake.brontoplayer.playback.BookSource
import com.aemake.brontoplayer.playback.ChapterNavigator
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File

/** Where the playback service records listening progress. */
interface ProgressStore {
    suspend fun saveProgress(id: String, positionMs: Long, chapterIndex: Int)

    /** Playback reached the end: the book is finished and starts over next time. */
    suspend fun markCompleted(id: String)

    suspend fun setFinished(id: String, finished: Boolean)
}

/** Single source of truth for the audiobook library. */
class LibraryRepository(
    context: Context,
    private val db: BrontoDatabase = BrontoDatabase.get(context),
) : ProgressStore, BookSource {

    private val bookDao = db.bookDao()
    private val chapterDao = db.chapterDao()
    private val bookmarkDao = db.bookmarkDao()
    private val grants = UriGrants(context.contentResolver)
    private val covers = CoverStore(File(context.filesDir, "covers"))
    private val importer = BookImporter(context, db, grants, covers)

    /** Serializes changes to the set of books, which grant cleanup and duplicate checks rely on. */
    private val membership = Mutex()

    // ----- Observation -----
    fun observeBooks(): Flow<List<BookEntity>> = bookDao.observeAll()
    fun observeBook(id: String): Flow<BookEntity?> = bookDao.observeById(id)
    fun observeChapters(id: String): Flow<List<ChapterEntity>> = chapterDao.observeForBook(id)
    fun observeBookmarks(id: String): Flow<List<BookmarkEntity>> = bookmarkDao.observeForBook(id)

    suspend fun getBook(id: String): BookEntity? = bookDao.getById(id)
    override suspend fun getChapters(id: String): List<ChapterEntity> = chapterDao.getForBook(id)

    // ----- Library membership -----

    suspend fun importDocuments(uris: List<Uri>): ImportResult = changeMembership { importer.importDocuments(uris) }

    suspend fun importFolder(treeUri: Uri): ImportResult = changeMembership { importer.importFolder(treeUri) }

    /** Removes [book] with its chapters and bookmarks. The audio file itself is left alone. */
    suspend fun removeBook(book: BookEntity) = changeMembership {
        bookDao.deleteById(book.id)
        book.coverPath?.let(covers::delete)
    }

    private suspend fun <T> changeMembership(change: suspend () -> T): T = withContext(Dispatchers.IO) {
        membership.withLock {
            change().also { grants.releaseUnused(bookDao.getAllIds()) }
        }
    }

    // ----- Progress -----

    override suspend fun saveProgress(id: String, positionMs: Long, chapterIndex: Int) =
        bookDao.updateProgress(id, positionMs, chapterIndex, System.currentTimeMillis())

    override suspend fun markCompleted(id: String) = bookDao.markCompleted(id, System.currentTimeMillis())

    override suspend fun setFinished(id: String, finished: Boolean) = bookDao.updateFinished(id, finished)

    /** Sets where a book that isn't loaded in the player will resume. */
    suspend fun moveResumePoint(id: String, positionMs: Long) = changeResumePoint(id) { positionMs }

    /** Shifts where a book that isn't loaded in the player will resume. */
    suspend fun shiftResumePoint(id: String, deltaMs: Long) = changeResumePoint(id) { it.resumePositionMs + deltaMs }

    private suspend fun changeResumePoint(id: String, target: (BookEntity) -> Long) = db.withTransaction {
        val book = bookDao.getById(id) ?: return@withTransaction
        // Just short of the end, because a position at the end counts as starting over.
        val end = if (book.durationMs > 0L) book.durationMs - 1 else Long.MAX_VALUE
        val position = target(book).coerceIn(0L, end)
        bookDao.updateResumePoint(id, position, ChapterNavigator.indexAt(chapterDao.getForBook(id), position))
    }

    /**
     * Corrects a stored duration that the file's headers understated, extending the last chapter to
     * match. Returns whether anything changed.
     */
    override suspend fun extendDuration(id: String, durationMs: Long): Boolean = db.withTransaction {
        val book = bookDao.getById(id) ?: return@withTransaction false
        if (durationMs - book.durationMs <= DURATION_TOLERANCE_MS) return@withTransaction false
        bookDao.updateDuration(id, durationMs)
        chapterDao.getForBook(id).lastOrNull()?.let { chapterDao.updateEnd(it.id, durationMs) }
        true
    }

    suspend fun setSpeed(id: String, speed: Float) = bookDao.updateSpeed(id, speed)

    // ----- Bookmarks -----

    suspend fun addBookmark(bookId: String, positionMs: Long, chapterIndex: Int, chapterTitle: String, note: String?): Long =
        bookmarkDao.insert(
            BookmarkEntity(
                bookId = bookId,
                positionMs = positionMs,
                chapterIndex = chapterIndex,
                chapterTitle = chapterTitle,
                note = note,
                createdAt = System.currentTimeMillis(),
            ),
        )

    suspend fun deleteBookmark(id: Long) = bookmarkDao.deleteById(id)
    suspend fun updateBookmarkNote(id: Long, note: String?) = bookmarkDao.updateNote(id, note)

    private companion object {
        /** Header and decoder durations routinely differ by rounding and encoder padding. */
        const val DURATION_TOLERANCE_MS = 1_000L
    }
}
