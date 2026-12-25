package com.aemake.brontoplayer.playback

import com.aemake.brontoplayer.testChapters
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ChapterNavigatorTest {

    private val chapters = testChapters("book", 0L, 10_000L, 20_000L, endMs = 30_000L)

    @Test
    fun `index follows chapter starts`() {
        assertEquals(0, ChapterNavigator.indexAt(chapters, 9_999L))
        assertEquals(1, ChapterNavigator.indexAt(chapters, 10_000L))
        assertEquals(2, ChapterNavigator.indexAt(chapters, 99_000L))
        assertEquals(0, ChapterNavigator.indexAt(emptyList(), 5_000L))
    }

    @Test
    fun `next stops at the last chapter`() {
        assertEquals(10_000L, ChapterNavigator.nextStart(chapters, 0L))
        assertNull(ChapterNavigator.nextStart(chapters, 25_000L))
        assertNull(ChapterNavigator.nextStart(emptyList(), 0L))
    }

    @Test
    fun `previous restarts a chapter that is under way`() {
        assertEquals(10_000L, ChapterNavigator.previousStart(chapters, 15_000L))
        assertEquals(0L, ChapterNavigator.previousStart(chapters, 12_000L))
        assertEquals(0L, ChapterNavigator.previousStart(chapters, 1_000L))
        assertNull(ChapterNavigator.previousStart(emptyList(), 1_000L))
    }

    @Test
    fun `end is the first one ahead and ignores empty chapters`() {
        assertEquals(10_000L, ChapterNavigator.endAfter(chapters, 0L))
        assertEquals(20_000L, ChapterNavigator.endAfter(chapters, 10_000L))
        assertNull("the last chapter ends with the book", ChapterNavigator.endAfter(chapters, 20_000L))
        assertNull(ChapterNavigator.endAfter(chapters, 30_000L))
        assertNull(ChapterNavigator.endAfter(testChapters("book", 0L, endMs = 0L), 0L))
    }
}
