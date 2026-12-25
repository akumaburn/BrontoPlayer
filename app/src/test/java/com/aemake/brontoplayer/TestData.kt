package com.aemake.brontoplayer

import com.aemake.brontoplayer.data.db.BookEntity
import com.aemake.brontoplayer.data.db.ChapterEntity

/** Contiguous chapters beginning at each of [starts], the last one ending at [endMs]. */
fun testChapters(bookId: String, vararg starts: Long, endMs: Long): List<ChapterEntity> =
    starts.mapIndexed { i, start ->
        ChapterEntity(
            bookId = bookId,
            index = i,
            title = "Chapter ${i + 1}",
            startMs = start,
            endMs = starts.getOrElse(i + 1) { endMs },
        )
    }

fun testBook(id: String, durationMs: Long = 30_000L, positionMs: Long = 0L, finished: Boolean = false) = BookEntity(
    id = id,
    title = "Title of $id",
    author = "Author",
    narrator = null,
    album = null,
    durationMs = durationMs,
    coverPath = null,
    chapterSource = "TEXT_TRACK",
    chapterCount = 3,
    positionMs = positionMs,
    addedAt = 1L,
    finished = finished,
)
