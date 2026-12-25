package com.aemake.brontoplayer.m4b

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.File

class Mp4ChapterParserTest {

    // ---------------------------------------------------------------------------------------------
    // The headline requirement: more than 255 chapters.
    // ---------------------------------------------------------------------------------------------

    @Test
    fun parses300ChapterTextTrack_singleChunkStco() {
        val n = 300
        val bytes = Mp4Builder.build(chapters(n), durationMs = n * CHAPTER_MS)
        val meta = parse(bytes)

        assertEquals(ChapterSource.TEXT_TRACK, meta.chapterSource)
        assertEquals(300, meta.chapters.size)
        assertEquals("Chapter 1", meta.chapters.first().title)
        assertEquals(0L, meta.chapters.first().startMs)
        assertEquals("Chapter 300", meta.chapters.last().title)
        assertEquals(299 * CHAPTER_MS, meta.chapters.last().startMs)
        assertEquals(300 * CHAPTER_MS, meta.chapters.last().endMs)
        // Every chapter index is sequential and titles line up.
        meta.chapters.forEachIndexed { i, ch ->
            assertEquals(i, ch.index)
            assertEquals("Chapter ${i + 1}", ch.title)
            assertEquals(i * CHAPTER_MS, ch.startMs)
        }
    }

    @Test
    fun parses300ChaptersWithCo64Offsets() {
        val n = 300
        val bytes = Mp4Builder.build(chapters(n), durationMs = n * CHAPTER_MS, offsetMode = Mp4Builder.OffsetMode.CO64)
        val meta = parse(bytes)
        assertEquals(ChapterSource.TEXT_TRACK, meta.chapterSource)
        assertEquals(300, meta.chapters.size)
        assertEquals("Chapter 250", meta.chapters[249].title)
        assertEquals(249 * CHAPTER_MS, meta.chapters[249].startMs)
    }

    @Test
    fun parses300ChaptersWithMultipleChunks() {
        val n = 300
        val bytes = Mp4Builder.build(
            chapters(n), durationMs = n * CHAPTER_MS, offsetMode = Mp4Builder.OffsetMode.MULTI_CHUNK_STCO,
        )
        val meta = parse(bytes)
        assertEquals(300, meta.chapters.size)
        // Spot-check a middle chapter to ensure stsc/stco walking is correct.
        assertEquals("Chapter 178", meta.chapters[177].title)
        assertEquals(177 * CHAPTER_MS, meta.chapters[177].startMs)
    }

    @Test
    fun handlesVeryLargeChapterCount() {
        val n = 2_000
        val bytes = Mp4Builder.build(chapters(n), durationMs = n * CHAPTER_MS)
        val meta = parse(bytes)
        assertEquals(ChapterSource.TEXT_TRACK, meta.chapterSource)
        assertEquals(2_000, meta.chapters.size)
        assertEquals("Chapter 2000", meta.chapters.last().title)
        assertEquals(1_999 * CHAPTER_MS, meta.chapters.last().startMs)
    }

    @Test
    fun textTrackIsPreferredOverChplWhenBothPresent() {
        val n = 300
        val bytes = Mp4Builder.build(chapters(n), durationMs = n * CHAPTER_MS, includeChpl = true)
        val meta = parse(bytes)
        // Even though a (truncated) chpl exists, the unlimited text track must win.
        assertEquals(ChapterSource.TEXT_TRACK, meta.chapterSource)
        assertEquals(300, meta.chapters.size)
    }

    // ---------------------------------------------------------------------------------------------
    // Nero chpl fallback and the 255 cap of its single-byte count layout.
    // ---------------------------------------------------------------------------------------------

    @Test
    fun fallsBackToNeroChplWhenNoTextTrack() {
        val n = 200
        val bytes = Mp4Builder.build(
            chapters(n), durationMs = n * CHAPTER_MS, includeTextTrack = false, includeChpl = true,
        )
        val meta = parse(bytes)
        assertEquals(ChapterSource.NERO_CHPL, meta.chapterSource)
        assertEquals(200, meta.chapters.size)
        assertEquals("Chapter 1", meta.chapters.first().title)
        assertEquals(199 * CHAPTER_MS, meta.chapters.last().startMs)
    }

    @Test
    fun singleByteChplCountIsCappedAt255Chapters() {
        // The layout ffmpeg writes has a single-byte count, so its writer stops at 255.
        val n = 300
        val bytes = Mp4Builder.build(
            chapters(n), durationMs = n * CHAPTER_MS, includeTextTrack = false, includeChpl = true,
        )
        val meta = parse(bytes)
        assertEquals(ChapterSource.NERO_CHPL, meta.chapterSource)
        assertEquals(255, meta.chapters.size)
    }

    // ---------------------------------------------------------------------------------------------
    // Title decoding
    // ---------------------------------------------------------------------------------------------

    @Test
    fun decodesUtf8UnicodeTitles() {
        val titles = listOf("Prólogo", "Глава 1", "第二章", "Chapter 📖")
        val specs = titles.mapIndexed { i, t -> Mp4Builder.ChapterSpec(t, i * CHAPTER_MS) }
        val bytes = Mp4Builder.build(specs, durationMs = titles.size * CHAPTER_MS)
        val meta = parse(bytes)
        assertEquals(titles, meta.chapters.map { it.title })
    }

    @Test
    fun decodesUtf16TitlesWithBom() {
        val titles = listOf("Préface", "Кафедра", "終わり")
        val specs = titles.mapIndexed { i, t -> Mp4Builder.ChapterSpec(t, i * CHAPTER_MS) }
        val bytes = Mp4Builder.build(specs, durationMs = titles.size * CHAPTER_MS, utf16Titles = true)
        val meta = parse(bytes)
        assertEquals(titles, meta.chapters.map { it.title })
    }

    @Test
    fun blankTitlesGetSyntheticNames() {
        val specs = listOf(
            Mp4Builder.ChapterSpec("", 0),
            Mp4Builder.ChapterSpec("Real Title", CHAPTER_MS),
        )
        val bytes = Mp4Builder.build(specs, durationMs = 2 * CHAPTER_MS)
        val meta = parse(bytes)
        assertEquals("Chapter 1", meta.chapters[0].title)
        assertEquals("Real Title", meta.chapters[1].title)
    }

    // ---------------------------------------------------------------------------------------------
    // Metadata, cover art, container quirks
    // ---------------------------------------------------------------------------------------------

    @Test
    fun parsesMetadataTagsAndCover() {
        val png = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A) + ByteArray(16) { it.toByte() }
        val bytes = Mp4Builder.build(
            chapters(5), durationMs = 5 * CHAPTER_MS,
            title = "My Book", author = "Jane Doe", narrator = "John Reader", album = "Series One",
            cover = png to 14,
        )
        val meta = parse(bytes)
        assertEquals("My Book", meta.title)
        assertEquals("Jane Doe", meta.author)
        assertEquals("John Reader", meta.narrator)
        assertEquals("Series One", meta.album)
        val cover = meta.coverArt
        assertNotNull(cover)
        assertEquals("image/png", cover?.mimeType)
        assertArrayEquals(png, cover?.bytes)
    }

    @Test
    fun parsesQuickTimeStyleMetaBox() {
        val bytes = Mp4Builder.build(
            chapters(3), durationMs = 3 * CHAPTER_MS, metaStyle = Mp4Builder.MetaStyle.QUICKTIME, title = "QT Book",
        )
        val meta = parse(bytes)
        assertEquals("QT Book", meta.title)
        assertEquals(3, meta.chapters.size)
    }

    @Test
    fun findsChapterTrackEvenWithoutTrefReference() {
        val bytes = Mp4Builder.build(chapters(10), durationMs = 10 * CHAPTER_MS, includeTref = false)
        val meta = parse(bytes)
        assertEquals(ChapterSource.TEXT_TRACK, meta.chapterSource)
        assertEquals(10, meta.chapters.size)
    }

    @Test
    fun chapterEndTimesAreContiguousAndBounded() {
        val n = 50
        val bytes = Mp4Builder.build(chapters(n), durationMs = n * CHAPTER_MS)
        val meta = parse(bytes)
        for (i in 0 until n - 1) {
            assertEquals(meta.chapters[i].endMs, meta.chapters[i + 1].startMs)
        }
        assertEquals(n * CHAPTER_MS, meta.chapters.last().endMs)
        meta.chapters.forEach { assertTrue(it.endMs >= it.startMs) }
    }

    @Test
    fun reportsNoChaptersWhenNonePresent() {
        val bytes = Mp4Builder.build(
            chapters(4), durationMs = 4 * CHAPTER_MS, includeTextTrack = false, includeChpl = false,
        )
        val meta = parse(bytes)
        assertEquals(ChapterSource.NONE, meta.chapterSource)
        assertTrue(meta.chapters.isEmpty())
        // Metadata/duration should still be available.
        assertEquals(4 * CHAPTER_MS, meta.durationMs)
        assertEquals("The Test Audiobook", meta.title)
    }

    @Test
    fun parsesViaRandomAccessFileSource() {
        val n = 300
        val bytes = Mp4Builder.build(chapters(n), durationMs = n * CHAPTER_MS)
        val tmp = File.createTempFile("bronto-test", ".m4b")
        try {
            tmp.writeBytes(bytes)
            val meta = Mp4ChapterParser.parse(tmp)
            assertEquals(300, meta.chapters.size)
            assertEquals(ChapterSource.TEXT_TRACK, meta.chapterSource)
        } finally {
            tmp.delete()
        }
    }

    @Test
    fun throwsOnNonMp4Input() {
        val notMp4 = "this is definitely not an mp4 file, no moov here".toByteArray()
        try {
            parse(notMp4)
            fail("Expected Mp4ParseException")
        } catch (e: Mp4ParseException) {
            assertTrue(e.message!!.contains("moov"))
        }
    }

    @Test
    fun durationAndCoverAbsentAreNullSafe() {
        val bytes = Mp4Builder.build(chapters(2), durationMs = 2 * CHAPTER_MS, cover = null)
        val meta = parse(bytes)
        assertNull(meta.coverArt)
    }

    // ---------------------------------------------------------------------------------------------
    // Robustness against corrupt sample tables (must not crash; should degrade gracefully).
    // ---------------------------------------------------------------------------------------------

    @Test
    fun corruptHugeSampleCountIsBoundedAndDoesNotCrash() {
        val n = 300
        val bytes = Mp4Builder.build(chapters(n), durationMs = n * CHAPTER_MS)
        // Overwrite the chapter track's stsz sample_count with 0xFFFFFFFF (would be a negative Int /
        // multi-GB allocation without bounds). Layout after the "stsz" type: version/flags(4),
        // sample_size(4), sample_count(4).
        val stsz = bytes.lastIndexOfFourCc("stsz")
        assertTrue("stsz present", stsz >= 0)
        for (k in 0 until 4) bytes[stsz + 12 + k] = 0xFF.toByte()

        // Must not throw (NegativeArraySize / OOM / AIOOBE); count is clamped to the real payload.
        val meta = parse(bytes)
        assertEquals(ChapterSource.TEXT_TRACK, meta.chapterSource)
        assertEquals(300, meta.chapters.size)
    }

    @Test
    fun unusableChapterTrackFallsBackToNeroChpl() {
        val n = 200
        val bytes = Mp4Builder.build(chapters(n), durationMs = n * CHAPTER_MS, includeChpl = true)
        // Corrupt the chapter track's stsc box type so the text track is unusable.
        val stsc = bytes.lastIndexOfFourCc("stsc")
        assertTrue("stsc present", stsc >= 0)
        "xxxx".toByteArray(Charsets.US_ASCII).copyInto(bytes, stsc)

        val meta = parse(bytes)
        assertEquals(ChapterSource.NERO_CHPL, meta.chapterSource)
        assertEquals(200, meta.chapters.size)
    }
}
