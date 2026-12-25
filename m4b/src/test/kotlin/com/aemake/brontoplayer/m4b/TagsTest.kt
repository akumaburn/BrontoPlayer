package com.aemake.brontoplayer.m4b

import com.aemake.brontoplayer.m4b.Mp4Builder.Layout
import com.aemake.brontoplayer.m4b.Mp4Builder.box
import com.aemake.brontoplayer.m4b.Mp4Builder.freeformTag
import com.aemake.brontoplayer.m4b.Mp4Builder.textTag
import com.aemake.brontoplayer.m4b.Mp4Builder.u32
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TagsTest {

    private fun withTags(tags: ByteArray, narrator: String? = "Composer", cover: Pair<ByteArray, Int>? = null) = parse(
        Mp4Builder.build(
            chapters(2), 2 * CHAPTER_MS, narrator = narrator, cover = cover, layout = Layout(extraTags = tags),
        ),
    )

    @Test
    fun narratorAtomBeatsFreeformAndComposer() {
        val tags = freeformTag("NARRATOR", "Freeform") + textTag("©nrt", "Dedicated")
        assertEquals("Dedicated", withTags(tags).narrator)
    }

    @Test
    fun freeformNarratorBeatsComposer() {
        assertEquals("Freeform", withTags(freeformTag("Narrator", "Freeform")).narrator)
    }

    @Test
    fun unrelatedFreeformTagIsIgnored() {
        assertEquals("Composer", withTags(freeformTag("ASIN", "B000")).narrator)
    }

    @Test
    fun damagedCoverDoesNotRejectTheBook() {
        // A data atom with no payload at the very end of the tag list.
        val meta = withTags(box("covr", box("data")))
        assertEquals("The Test Audiobook", meta.title)
        assertNull(meta.coverArt)
        assertEquals(2, meta.chapters.size)
    }

    @Test
    fun tagsAfterADamagedOneAreStillRead() {
        val meta = withTags(box("covr", box("data", u32(13))) + box("----", box("name")) + textTag("©nrt", "Reader"))
        assertEquals("Reader", meta.narrator)
        assertEquals("The Test Audiobook", meta.title)
    }

    @Test
    fun damagedTagTreeKeepsNeroChapters() {
        val bytes = Mp4Builder.build(chapters(3), 3 * CHAPTER_MS, includeTextTrack = false, includeChpl = true)
        // Break the first tag's size so the tag list cannot be walked.
        val patched = bytes.patched(bytes.lastIndexOfFourCc("©nam") - 4, u32(3))
        assertEquals(3, parse(patched).chapters.size)
    }

    @Test
    fun largestCoverWithinTheLimitIsReadAndOversizedOnesAreSkipped() {
        val art = ByteArray(1_000_000) { it.toByte() }
        assertArrayEquals(art, withTags(ByteArray(0), cover = art to 13).coverArt?.bytes)

        val oversized = withTags(ByteArray(0), cover = ByteArray(33 * 1024 * 1024) to 13)
        assertTrue("oversized cover is skipped", oversized.coverArt == null)
        assertEquals("The Test Audiobook", oversized.title)
    }
}
