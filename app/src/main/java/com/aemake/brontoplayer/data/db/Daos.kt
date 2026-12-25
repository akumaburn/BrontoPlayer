package com.aemake.brontoplayer.data.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Update
import kotlinx.coroutines.flow.Flow

@Dao
interface BookDao {
    @Query("SELECT * FROM books")
    fun observeAll(): Flow<List<BookEntity>>

    @Query("SELECT * FROM books WHERE id = :id")
    fun observeById(id: String): Flow<BookEntity?>

    @Query("SELECT * FROM books WHERE id = :id")
    suspend fun getById(id: String): BookEntity?

    @Query("SELECT id FROM books")
    suspend fun getAllIds(): List<String>

    /** Returns -1 when a book with the same id already exists. */
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insert(book: BookEntity): Long

    @Update
    suspend fun update(book: BookEntity)

    @Query("UPDATE books SET positionMs = :positionMs, currentChapterIndex = :chapterIndex, lastPlayedAt = :playedAt WHERE id = :id")
    suspend fun updateProgress(id: String, positionMs: Long, chapterIndex: Int, playedAt: Long)

    /** Moves the resume point without counting as playback. */
    @Query("UPDATE books SET positionMs = :positionMs, currentChapterIndex = :chapterIndex, finished = 0 WHERE id = :id")
    suspend fun updateResumePoint(id: String, positionMs: Long, chapterIndex: Int)

    @Query("UPDATE books SET durationMs = :durationMs WHERE id = :id")
    suspend fun updateDuration(id: String, durationMs: Long)

    @Query("UPDATE books SET speed = :speed WHERE id = :id")
    suspend fun updateSpeed(id: String, speed: Float)

    @Query("UPDATE books SET finished = :finished WHERE id = :id AND finished != :finished")
    suspend fun updateFinished(id: String, finished: Boolean)

    /** Records that playback reached the end: the book is finished and starts over next time. */
    @Query("UPDATE books SET finished = 1, positionMs = 0, currentChapterIndex = 0, lastPlayedAt = :playedAt WHERE id = :id")
    suspend fun markCompleted(id: String, playedAt: Long)

    @Query("DELETE FROM books WHERE id = :id")
    suspend fun deleteById(id: String)
}

@Dao
interface ChapterDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertAll(chapters: List<ChapterEntity>)

    @Query("SELECT * FROM chapters WHERE bookId = :bookId ORDER BY `index` ASC")
    fun observeForBook(bookId: String): Flow<List<ChapterEntity>>

    @Query("SELECT * FROM chapters WHERE bookId = :bookId ORDER BY `index` ASC")
    suspend fun getForBook(bookId: String): List<ChapterEntity>

    @Query("UPDATE chapters SET endMs = :endMs WHERE id = :id")
    suspend fun updateEnd(id: Long, endMs: Long)

    @Query("UPDATE chapters SET bookId = :newBookId WHERE bookId = :oldBookId")
    suspend fun moveToBook(oldBookId: String, newBookId: String)

    @Query("DELETE FROM chapters WHERE bookId = :bookId")
    suspend fun deleteForBook(bookId: String)
}

@Dao
interface BookmarkDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(bookmark: BookmarkEntity): Long

    @Query("SELECT * FROM bookmarks WHERE bookId = :bookId ORDER BY positionMs ASC")
    fun observeForBook(bookId: String): Flow<List<BookmarkEntity>>

    @Query("UPDATE bookmarks SET note = :note WHERE id = :id")
    suspend fun updateNote(id: Long, note: String?)

    @Query("UPDATE bookmarks SET bookId = :newBookId WHERE bookId = :oldBookId")
    suspend fun moveToBook(oldBookId: String, newBookId: String)

    @Query("DELETE FROM bookmarks WHERE id = :id")
    suspend fun deleteById(id: Long)
}
