package com.aemake.brontoplayer.data

import android.content.Context
import android.net.Uri
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.aemake.brontoplayer.data.db.BookEntity
import com.aemake.brontoplayer.data.db.BrontoDatabase
import com.aemake.brontoplayer.data.repository.BookImporter
import com.aemake.brontoplayer.data.repository.LibraryRepository
import com.aemake.brontoplayer.testBook
import com.aemake.brontoplayer.testChapters
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class LibraryRepositoryTest {

    @get:Rule
    val folder = TemporaryFolder()

    private val context = ApplicationProvider.getApplicationContext<Context>()
    private lateinit var db: BrontoDatabase
    private lateinit var library: LibraryRepository
    private lateinit var documents: FakeDocuments

    @Before
    fun setUp() {
        db = Room.inMemoryDatabaseBuilder(context, BrontoDatabase::class.java).build()
        library = LibraryRepository(context, db)
        documents = Robolectric.buildContentProvider(FakeDocuments::class.java).create(FakeDocuments.AUTHORITY).get()
        documents.root = folder.root
    }

    @After
    fun tearDown() = db.close()

    private fun file(name: String, content: ByteArray = tinyAudiobook()): Uri {
        folder.newFile(name).writeBytes(content)
        return documents.document(name)
    }

    private suspend fun books(): List<BookEntity> = library.observeBooks().first()
    private fun grants(): List<Uri> = context.contentResolver.persistedUriPermissions.map { it.uri }

    private suspend fun addBook(book: BookEntity) {
        db.bookDao().insert(book)
        db.chapterDao().insertAll(testChapters(book.id, 0L, 10_000L, 20_000L, endMs = book.durationMs))
    }

    // ----- Import -----

    @Test
    fun `importing a file adds the book with its chapters`() = runBlocking {
        val uri = file("Dune.m4b")
        val result = library.importDocuments(listOf(uri))
        assertEquals(1, result.imported)
        val book = books().single()
        assertEquals("Dune", book.title)
        assertEquals(30_000L, book.durationMs)
        assertEquals("a new book follows the default speed", 1.5f, book.speedOr(1.5f))
        assertEquals(listOf("Part 1", "Part 2", "Part 3"), library.getChapters(book.id).map { it.title })
        assertEquals(listOf(uri), grants())
    }

    @Test
    fun `a file that cannot be parsed is reported and its access released`() = runBlocking {
        val result = library.importDocuments(listOf(file("notes.m4b", "not audio at all".toByteArray()), file("ok.m4b")))
        assertEquals(1, result.imported)
        assertEquals("notes.m4b", result.failures.single().fileName)
        assertEquals(listOf(documents.document("ok.m4b")), grants())
    }

    @Test
    fun `a folder scan takes only supported files and skips known ones`() = runBlocking {
        val picked = file("a.m4b")
        file("b.M4A")
        file("song.mp3", byteArrayOf(1, 2, 3))
        file("cover.jpg", byteArrayOf(1, 2, 3))
        library.importDocuments(listOf(picked))

        val result = library.importFolder(documents.tree)
        assertEquals(1, result.imported)
        assertEquals("the same document has a different URI inside a folder", 1, result.skipped)
        assertTrue(result.failures.isEmpty())
        assertEquals(2, books().size)
    }

    @Test
    fun `concurrent imports of the same file add it once`() = runBlocking {
        val uri = file("a.m4b")
        val results = List(4) { async { library.importDocuments(listOf(uri)) } }.awaitAll()
        assertEquals(1, results.sumOf { it.imported })
        assertEquals(3, library.getChapters(books().single().id).size)
    }

    @Test
    fun `adding a restored book's file again reconnects it and keeps progress and bookmarks`() = runBlocking {
        file("a.m4b")
        val oldId = documents.document("a.m4b").toString()
        addBook(testBook(oldId, positionMs = 12_000L)) // Present in the database, but without a grant.
        library.addBookmark(oldId, 5_000L, 0, "Chapter 1", "note")

        val result = library.importFolder(documents.tree)
        assertEquals(1, result.restored)
        val book = books().single()
        assertEquals(documents.documentInTree("a.m4b").toString(), book.id)
        assertEquals(12_000L, book.positionMs)
        assertEquals(3, library.getChapters(book.id).size)
        assertEquals("note", library.observeBookmarks(book.id).first().single().note)
    }

    @Test
    fun `a different file with a known document id leaves the book alone`() = runBlocking {
        val uri = file("a.m4b", tinyAudiobook(durationMs = 90_000, chapterStartsMs = listOf(0, 40_000)))
        val known = testBook(uri.toString(), positionMs = 12_000L).copy(coverPath = "/missing.img")
        addBook(known)
        repeat(2) {
            val result = library.importDocuments(listOf(uri))
            assertTrue(result.failures.single().reason.contains(known.title))
            assertTrue("the book can't play the wrong file", grants().isEmpty())
        }
        assertEquals(known, books().single())
        assertEquals(3, library.getChapters(known.id).size)
    }

    @Test
    fun `a different file in a known folder does not overwrite a book without its cover`() = runBlocking {
        file("a.m4b", tinyAudiobook(durationMs = 90_000, chapterStartsMs = listOf(0, 40_000)))
        val known = testBook(documents.documentInTree("a.m4b").toString()).copy(coverPath = "/missing.img")
        addBook(known)
        repeat(2) { assertEquals(1, library.importFolder(documents.tree).failures.size) }
        assertEquals(known, books().single())
    }

    @Test
    fun `restored duplicates of one file are merged with the latest progress`() = runBlocking {
        val picked = file("a.m4b").toString()
        val inFolder = documents.documentInTree("a.m4b").toString()
        addBook(testBook(picked, positionMs = 12_000L).copy(lastPlayedAt = 200L))
        addBook(testBook(inFolder, positionMs = 3_000L).copy(lastPlayedAt = 100L))
        library.addBookmark(picked, 5_000L, 0, "Chapter 1", "picked")
        library.addBookmark(inFolder, 6_000L, 0, "Chapter 1", "folder")

        assertEquals(1, library.importFolder(documents.tree).restored)
        val book = books().single()
        assertEquals(inFolder, book.id)
        assertEquals(12_000L, book.positionMs)
        assertEquals(3, library.getChapters(inFolder).size)
        assertEquals(listOf("picked", "folder"), library.observeBookmarks(inFolder).first().map { it.note })
        assertEquals("nothing left to restore", 1, library.importFolder(documents.tree).skipped)
    }

    @Test
    fun `a book without chapters is repaired by importing it again`() = runBlocking {
        val uri = file("a.m4b")
        library.importDocuments(listOf(uri))
        db.chapterDao().deleteForBook(uri.toString())
        assertEquals(1, library.importDocuments(listOf(uri)).restored)
        assertEquals(3, library.getChapters(uri.toString()).size)
    }

    @Test
    fun `removing the last book of a folder releases the folder`() = runBlocking {
        file("a.m4b")
        file("b.m4b")
        library.importFolder(documents.tree)
        val (first, second) = books()
        library.removeBook(first)
        assertEquals(listOf(documents.tree), grants())
        library.removeBook(second)
        assertTrue(grants().isEmpty())
        assertTrue(library.getChapters(first.id).isEmpty())
    }

    @Test
    fun `only MP4 audio files are recognised in folders`() {
        assertTrue(BookImporter.isAudiobookFile("Book.M4B", null))
        assertTrue(BookImporter.isAudiobookFile("no extension", "audio/mp4"))
        assertFalse(BookImporter.isAudiobookFile("song.mp3", "audio/mpeg"))
        assertFalse(BookImporter.isAudiobookFile("raw.aac", "audio/aac"))
        assertFalse(BookImporter.isAudiobookFile(null, null))
    }

    // ----- Progress -----

    @Test
    fun `marking finished and back keeps the position`() = runBlocking {
        addBook(testBook("a", positionMs = 12_000L))
        library.setFinished("a", true)
        val finished = library.getBook("a")!!
        assertEquals(1f, finished.progress)
        assertEquals("a finished book starts over", 0L, finished.resumePositionMs)
        library.setFinished("a", false)
        assertEquals(12_000L, library.getBook("a")!!.resumePositionMs)
    }

    @Test
    fun `completing a book resets it to the start`() = runBlocking {
        addBook(testBook("a", positionMs = 29_000L))
        library.markCompleted("a")
        val book = library.getBook("a")!!
        assertTrue(book.finished)
        assertEquals(0L, book.positionMs)
        assertEquals(0, book.currentChapterIndex)
    }

    @Test
    fun `moving the resume point is relative, bounded and not counted as playback`() = runBlocking {
        addBook(testBook("a", positionMs = 9_000L))
        List(3) { async { library.shiftResumePoint("a", 5_000L) } }.awaitAll()
        var book = library.getBook("a")!!
        assertEquals(24_000L, book.positionMs)
        assertEquals(2, book.currentChapterIndex)
        assertEquals(0L, book.lastPlayedAt)
        library.shiftResumePoint("a", -99_000L)
        assertEquals(0L, library.getBook("a")!!.positionMs)
        library.shiftResumePoint("a", 99_000L)
        assertEquals("the end does not start the book over", 29_999L, library.getBook("a")!!.resumePositionMs)
        library.setFinished("a", true)
        library.moveResumePoint("a", 11_000L)
        book = library.getBook("a")!!
        assertEquals(11_000L, book.resumePositionMs)
        assertFalse(book.finished)
    }

    @Test
    fun `a longer real duration extends the last chapter`() = runBlocking {
        addBook(testBook("a", durationMs = 30_000L))
        assertFalse(library.extendDuration("a", 30_400L))
        assertFalse(library.extendDuration("a", 20_000L))
        assertTrue(library.extendDuration("a", 45_000L))
        assertEquals(45_000L, library.getBook("a")!!.durationMs)
        assertEquals(45_000L, library.getChapters("a").last().endMs)
        assertFalse(library.extendDuration("missing", 45_000L))
    }

    @Test
    fun `saving progress leaves the chosen speed alone`() = runBlocking {
        addBook(testBook("a"))
        library.setSpeed("a", 1.25f)
        library.saveProgress("a", 11_000L, 1)
        val book = library.getBook("a")!!
        assertEquals(1.25f, book.speedOr(2f))
        assertEquals(11_000L, book.positionMs)
        assertNull(library.getBook("b"))
    }
}
