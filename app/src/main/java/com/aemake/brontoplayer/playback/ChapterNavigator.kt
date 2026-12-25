package com.aemake.brontoplayer.playback

import com.aemake.brontoplayer.data.db.ChapterEntity

/** Position arithmetic over a book's chapters, which are ordered by start time. */
object ChapterNavigator {

    /** How far into a chapter "previous" restarts it instead of going to the one before. */
    private const val RESTART_THRESHOLD_MS = 3_000L

    fun indexAt(chapters: List<ChapterEntity>, positionMs: Long): Int =
        chapters.indexOfLast { positionMs >= it.startMs }.coerceAtLeast(0)

    /** Start of the chapter after the one at [positionMs], or null in the last chapter. */
    fun nextStart(chapters: List<ChapterEntity>, positionMs: Long): Long? =
        chapters.getOrNull(indexAt(chapters, positionMs) + 1)?.startMs

    /** Start of the current chapter or, when already near it, of the previous one. */
    fun previousStart(chapters: List<ChapterEntity>, positionMs: Long): Long? {
        val index = indexAt(chapters, positionMs)
        val current = chapters.getOrNull(index) ?: return null
        if (positionMs - current.startMs > RESTART_THRESHOLD_MS) return current.startMs
        return (chapters.getOrNull(index - 1) ?: current).startMs
    }

    /** End of the chapter being played at [positionMs], or null in the last one, which ends with the book. */
    fun endAfter(chapters: List<ChapterEntity>, positionMs: Long): Long? {
        val playable = chapters.filter { it.endMs > it.startMs }
        return playable.dropLast(1).firstOrNull { it.endMs > positionMs }?.endMs
    }
}
