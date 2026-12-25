package com.aemake.brontoplayer.m4b

import com.aemake.brontoplayer.m4b.Mp4Builder.ChapterSpec
import com.aemake.brontoplayer.m4b.Mp4Builder.ChplLayout
import com.aemake.brontoplayer.m4b.Mp4Builder.Layout
import com.aemake.brontoplayer.m4b.Mp4Builder.box
import com.aemake.brontoplayer.m4b.Mp4Builder.fullBox
import com.aemake.brontoplayer.m4b.Mp4Builder.mdhd
import com.aemake.brontoplayer.m4b.Mp4Builder.mvhd
import com.aemake.brontoplayer.m4b.Mp4Builder.u16
import com.aemake.brontoplayer.m4b.Mp4Builder.u32
import com.aemake.brontoplayer.m4b.Mp4Builder.u32Table
import com.aemake.brontoplayer.m4b.Mp4Builder.u64
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ChapterSelectionTest {

    // ---- chapters outside the book's duration ----

    @Test
    fun chapterPastTheEndIsDroppedAndNumberingStaysSequential() {
        val specs = listOf(ChapterSpec("", 0), ChapterSpec("Two", 30_000), ChapterSpec("Stray", 90_000))
        val meta = parse(Mp4Builder.build(specs, durationMs = 60_000))
        assertEquals(listOf("Chapter 1", "Two"), meta.chapters.map { it.title })
        assertEquals(listOf(0, 1), meta.chapters.map { it.index })
        assertEquals(60_000L, meta.chapters.last().endMs)
    }

    @Test
    fun oneChapterIsKeptWhenAllStartPastTheEnd() {
        val specs = listOf(ChapterSpec("Only", 90_000), ChapterSpec("Other", 95_000))
        val meta = parse(
            Mp4Builder.build(specs, durationMs = 60_000, includeTextTrack = false, includeChpl = true),
        )
        val only = meta.chapters.single()
        assertEquals("Only", only.title)
        assertTrue(only.startMs in 0 until 60_000)
        assertEquals(60_000L, only.endMs)
    }

    // ---- chpl layouts ----

    private fun chplOnly(n: Int, layout: ChplLayout) = parse(
        Mp4Builder.build(
            chapters(n), n * CHAPTER_MS, includeTextTrack = false, includeChpl = true,
            layout = Layout(chplLayout = layout),
        ),
    )

    @Test
    fun readsMoreThan255ChaptersFromIntCountChpl() {
        val meta = chplOnly(300, ChplLayout.V1_INT_COUNT)
        assertEquals(ChapterSource.NERO_CHPL, meta.chapterSource)
        assertEquals(300, meta.chapters.size)
        assertEquals("Chapter 300", meta.chapters.last().title)
        assertEquals(299 * CHAPTER_MS, meta.chapters.last().startMs)
    }

    @Test
    fun readsVersion0Chpl() {
        val meta = chplOnly(12, ChplLayout.V0_BYTE_COUNT)
        assertEquals(12, meta.chapters.size)
        assertEquals("Chapter 12", meta.chapters.last().title)
    }

    @Test
    fun implausibleIntCountFallsBackToTheByteCount() {
        val bytes = Mp4Builder.build(chapters(20), 20 * CHAPTER_MS, includeTextTrack = false, includeChpl = true)
        // Garbage in the reserved field makes the 32-bit reading far exceed the box.
        val patched = bytes.patched(bytes.lastIndexOfFourCc("chpl") + 4 + 5, byteArrayOf(0x7F))
        assertEquals(20, parse(patched).chapters.size)
    }

    // ---- text track versus chpl ----

    @Test
    fun chplBeatsAnUnreferencedTextTrack() {
        val bytes = Mp4Builder.build(
            chapters(40) { "Lyric $it" }, 40 * CHAPTER_MS, includeTref = false, includeChpl = true,
            layout = Layout(chplChapters = chapters(4) { "Real ${it + 1}" }),
        )
        val meta = parse(bytes)
        assertEquals(ChapterSource.NERO_CHPL, meta.chapterSource)
        assertEquals(listOf("Real 1", "Real 2", "Real 3", "Real 4"), meta.chapters.map { it.title })
    }

    @Test
    fun longerUnreferencedTextTrackBeatsAChplAtTheByteCountCap() {
        val meta = parse(
            Mp4Builder.build(chapters(300), 300 * CHAPTER_MS, includeTref = false, includeChpl = true),
        )
        assertEquals(ChapterSource.TEXT_TRACK, meta.chapterSource)
        assertEquals(300, meta.chapters.size)
    }

    // ---- stts coverage ----

    @Test
    fun missingTimesFallBackToChpl() {
        val meta = parse(
            Mp4Builder.build(
                chapters(5), 5 * CHAPTER_MS, includeChpl = true, layout = Layout(textStts = u32Table("stts")),
            ),
        )
        assertEquals(ChapterSource.NERO_CHPL, meta.chapterSource)
        assertEquals(5, meta.chapters.size)
    }

    @Test
    fun missingTimesWithoutChplMeanNoChapters() {
        val meta = parse(
            Mp4Builder.build(chapters(5), 5 * CHAPTER_MS, layout = Layout(textStts = u32Table("stts"))),
        )
        assertEquals(ChapterSource.NONE, meta.chapterSource)
    }

    @Test
    fun oneUncoveredSampleStartsWhereTheTableEnds() {
        val stts = u32Table("stts", listOf(4, CHAPTER_MS))
        val meta = parse(
            Mp4Builder.build(chapters(5), 5 * CHAPTER_MS, includeChpl = true, layout = Layout(textStts = stts)),
        )
        assertEquals(ChapterSource.TEXT_TRACK, meta.chapterSource)
        assertEquals((0 until 5).map { it * CHAPTER_MS }, meta.chapters.map { it.startMs })
    }

    @Test
    fun severalUncoveredSamplesPreferChplElseTruncate() {
        val layout = Layout(textStts = u32Table("stts", listOf(2, CHAPTER_MS)))
        val withChpl = parse(Mp4Builder.build(chapters(5), 5 * CHAPTER_MS, includeChpl = true, layout = layout))
        assertEquals(ChapterSource.NERO_CHPL, withChpl.chapterSource)
        assertEquals(5, withChpl.chapters.size)

        val without = parse(Mp4Builder.build(chapters(5), 5 * CHAPTER_MS, layout = layout))
        assertEquals(ChapterSource.TEXT_TRACK, without.chapterSource)
        assertEquals(listOf(0L, 30_000L, 60_000L), without.chapters.map { it.startMs })
    }

    // ---- edit lists ----

    private fun elstV0(vararg entries: Pair<Long, Long>) = box(
        "edts",
        fullBox(
            "elst", 0, 0, u32(entries.size),
            *entries.map { (duration, mediaTime) -> u32(duration) + u32(mediaTime) + u16(1) + u16(0) }.toTypedArray(),
        ),
    )

    private fun elstV1(vararg entries: Pair<Long, Long>) = box(
        "edts",
        fullBox(
            "elst", 1, 0, u32(entries.size),
            *entries.map { (duration, mediaTime) -> u64(duration) + u64(mediaTime) + u16(1) + u16(0) }.toTypedArray(),
        ),
    )

    private fun startsWith(edits: ByteArray) = parse(
        Mp4Builder.build(
            chapters(3), durationMs = 100_000,
            layout = Layout(
                mvhd = mvhd(duration = 60_000, timescale = 600), // 100 s
                mvhdAfterTracks = true,
                textEdits = edits,
                textMdhd = mdhd(0, timescale = 1_000),
            ),
        ),
    ).chapters.map { it.startMs }

    @Test
    fun leadingEmptyEditDelaysChapters() {
        // 3000 / 600 = 5 s in the movie timescale.
        assertEquals(listOf(5_000L, 35_000L, 65_000L), startsWith(elstV0(3_000L to -1L, 57_000L to 0L)))
        assertEquals(listOf(5_000L, 35_000L, 65_000L), startsWith(elstV1(3_000L to -1L, 57_000L to 0L)))
    }

    @Test
    fun mediaTimeAdvancesChaptersAndClampsAtZero() {
        // 10000 / 1000 = 10 s in the media timescale.
        assertEquals(listOf(0L, 20_000L, 50_000L), startsWith(elstV0(60_000L to 10_000L)))
    }

    @Test
    fun editListEntryCountIsBoundedByTheBox() {
        val edits = elstV0(3_000L to -1L, 57_000L to 0L)
        val countAt = edits.lastIndexOfFourCc("elst") + 8
        val patched = edits.patched(countAt, u32(0xFFFFFFFF))
        assertEquals(listOf(5_000L, 35_000L, 65_000L), startsWith(patched))
    }

    // ---- box order ----

    @Test
    fun sampleTableMayPrecedeTheHandler() {
        val meta = parse(
            Mp4Builder.build(chapters(3), 3 * CHAPTER_MS, layout = Layout(textMinfBeforeHdlr = true)),
        )
        assertEquals(ChapterSource.TEXT_TRACK, meta.chapterSource)
        assertEquals("Chapter 3", meta.chapters.last().title)
    }
}
