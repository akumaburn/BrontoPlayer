package com.aemake.brontoplayer.m4b

import com.aemake.brontoplayer.m4b.Mp4Builder.Layout
import com.aemake.brontoplayer.m4b.Mp4Builder.box
import com.aemake.brontoplayer.m4b.Mp4Builder.fourcc
import com.aemake.brontoplayer.m4b.Mp4Builder.fullBox
import com.aemake.brontoplayer.m4b.Mp4Builder.u32
import com.aemake.brontoplayer.m4b.Mp4Builder.u32Table
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

class HostileFileTest {

    private fun moovStart(bytes: ByteArray) = bytes.lastIndexOfFourCc("moov") - 4

    // ---- sample tables ----

    @Test(timeout = 20_000)
    fun sampleSizeLargerThanTheFileOnlyLosesThatTitle() {
        val bytes = Mp4Builder.build(chapters(3), 3 * CHAPTER_MS)
        val firstSize = bytes.lastIndexOfFourCc("stsz") + 16
        for (size in listOf(0x7FFFFFF0L, 0xFFFFFFFFL)) {
            val meta = parse(bytes.patched(firstSize + 4, u32(size)))
            assertEquals(listOf(0L, 30_000L, 60_000L), meta.chapters.map { it.startMs })
            assertEquals("Chapter 1", meta.chapters[0].title)
            assertEquals("Chapter 2", meta.chapters[1].title) // synthetic
        }
    }

    @Test(timeout = 20_000)
    fun uniformSampleCountIsBoundedByTheFile() {
        val layout = Layout(
            textStsz = fullBox("stsz", 0, 0, u32(11), u32(0xFFFFFFFF)),
            textStsc = u32Table("stsc", listOf(1, 0xFFFFFFFF, 1)),
            textStts = u32Table("stts", listOf(0xFFFFFFFF, 1)),
        )
        val bytes = Mp4Builder.build(chapters(3), 3 * CHAPTER_MS, layout = layout)
        val meta = parse(bytes)
        assertTrue("${meta.chapters.size}", meta.chapters.size in 1..bytes.size / 11)
        assertEquals("Chapter 1", meta.chapters[0].title)
    }

    @Test(timeout = 20_000)
    fun hugeFirstChunkValuesDoNotSpin() {
        val rows = (0 until 200).map { listOf(if (it % 2 == 0) 0L else 0x7FFFFFFFL, 0L, 1L) }
        val layout = Layout(textStsc = u32Table("stsc", *rows.toTypedArray()))
        val meta = parse(Mp4Builder.build(chapters(3), 3 * CHAPTER_MS, includeChpl = true, layout = layout))
        assertEquals(ChapterSource.NERO_CHPL, meta.chapterSource)
    }

    @Test(timeout = 20_000)
    fun alternatingChunkRunsStayLinear() {
        val n = 50_000
        val rows = (0 until n).map { listOf(if (it % 2 == 0) 1L else n + 1L, 0L, 1L) }
        val layout = Layout(textStsc = u32Table("stsc", *rows.toTypedArray()))
        val bytes = Mp4Builder.build(
            chapters(n), n * CHAPTER_MS, offsetMode = Mp4Builder.OffsetMode.MULTI_CHUNK_STCO, layout = layout,
        )
        assertEquals(ChapterSource.NONE, parse(bytes).chapterSource)
    }

    @Test(timeout = 60_000)
    fun manySamplesWithHugeOverlappingTitlesStayBounded() {
        val n = 90_000L
        // Every one-sample chunk points at the same 60 KB title.
        val title = "x".repeat(60_000)
        val tables = Layout(
            textStsz = fullBox("stsz", 0, 0, u32(0), u32(n), ByteArray((n * 4).toInt()) { u32(60_002)[it % 4] }),
            textStts = u32Table("stts", listOf(n, 1)),
            textStsc = u32Table("stsc", listOf(1, 1, 1)),
        )
        val base = Mp4Builder.build(chapters(1) { title }, 100_000, layout = tables)
        val dataOffset = base.lastIndexOfFourCc("mdat") + 4
        val chunkTable = u32Table("stco", *Array(n.toInt()) { listOf(dataOffset.toLong()) })
        val withChunks = Mp4Builder.build(
            chapters(1) { title }, 100_000,
            layout = Layout(
                textStsz = tables.textStsz!! + chunkTable,
                textStts = tables.textStts,
                textStsc = tables.textStsc,
            ),
        )
        // The builder's own single-entry stco follows; disable it so the shared table applies.
        val own = withChunks.lastIndexOfFourCc("stco")
        val meta = parse(withChunks.patched(own, fourcc("free")))
        assertEquals(n.toInt(), meta.chapters.size)
        assertTrue(meta.chapters.sumOf { it.title.length.toLong() } < 32L * 1024 * 1024)
    }

    @Test(timeout = 20_000)
    fun repeatedSampleTablesAreReadOnce() {
        val uniform = fullBox("stsz", 0, 0, u32(1), u32(0xFFFFFFFF))
        val repeated = ByteArray(uniform.size * 200_000) { uniform[it % uniform.size] }
        val bytes = Mp4Builder.build(chapters(3), 3 * CHAPTER_MS, layout = Layout(textStsz = repeated))
        assertEquals("Chapter 1", parse(bytes).chapters.first().title)
    }

    // ---- moov size ----

    @Test(timeout = 20_000)
    fun moovLargerThanTheFileIsRejectedClearly() {
        val bytes = Mp4Builder.build(chapters(3), 3 * CHAPTER_MS)
        val e = assertThrows(Mp4ParseException::class.java) {
            parse(bytes.patched(moovStart(bytes), u32(90L * 1024 * 1024)))
        }
        assertTrue(e.message!!, e.message!!.contains("truncated"))
    }

    @Test(timeout = 20_000)
    fun audioSampleTablesAreNotRead() {
        val samples = 1_000_000
        val stbl = box("stbl", fullBox("stsz", 0, 0, u32(0), u32(samples), ByteArray(samples * 4)))
        val bytes = Mp4Builder.build(chapters(300), 300 * CHAPTER_MS, layout = Layout(audioStbl = stbl))
        val source = RecordingSource(bytes)
        assertEquals(300, Mp4ChapterParser.parse(source).chapters.size)
        assertTrue("read ${source.totalRead}", source.totalRead < 200_000)
    }

    @Test(timeout = 20_000)
    fun moovOverHundredMegabytesIsAccepted() {
        val filler = 200L * 1024 * 1024
        val bytes = Mp4Builder.build(chapters(300), 300 * CHAPTER_MS)
        val moov = moovStart(bytes)
        val grown = bytes.patched(moov, u32(bytes.size - moov + 8 + filler)) + u32(8 + filler) + fourcc("free")
        val source = RecordingSource(grown, size = grown.size + filler)
        assertEquals(300, Mp4ChapterParser.parse(source).chapters.size)
        assertTrue("largest ${source.largestRead}", source.largestRead < 100_000)
    }

    @Test(timeout = 60_000)
    fun endlessTinyBoxesTerminate() {
        val tiny = u32(8) + fourcc("free")
        val junk = ByteArray(80_000_000) { tiny[it % 8] }
        assertThrows(Mp4ParseException::class.java) { parse(junk) }
    }

    // ---- tracks ----

    @Test
    fun fileWithoutAudioTrackIsRejected() {
        val bytes = Mp4Builder.build(chapters(3), 3 * CHAPTER_MS, layout = Layout(audioHandler = "vide"))
        val e = assertThrows(Mp4ParseException::class.java) { parse(bytes) }
        assertTrue(e.message!!, e.message!!.contains("audio"))
    }

    @Test
    fun damagedTrackReferenceKeepsTheAudioTrack() {
        val bytes = Mp4Builder.build(chapters(3), 3 * CHAPTER_MS)
        val meta = parse(bytes.patched(bytes.lastIndexOfFourCc("chap") - 4, u32(2)))
        assertEquals(3, meta.chapters.size)
    }

    // ---- damage versus I/O failure ----

    @Test
    fun readErrorsAreReportedRatherThanHidden() {
        // The cover is optional, but failing to read it is an I/O problem and not damage.
        val bytes = Mp4Builder.build(chapters(3), 3 * CHAPTER_MS, cover = ByteArray(100_000) to 13)
        val failing = object : SeekableSource by ByteArraySource(bytes) {
            private val delegate = ByteArraySource(bytes)
            override fun readAt(position: Long, dest: ByteArray, destOffset: Int, length: Int): Int {
                if (length >= 100_000) throw IOException("card removed")
                return delegate.readAt(position, dest, destOffset, length)
            }
        }
        val e = assertThrows(IOException::class.java) { Mp4ChapterParser.parse(failing) }
        assertEquals("card removed", e.message)
    }

    @Test(timeout = 120_000)
    fun everySingleByteCorruptionIsHandled() {
        val bytes = Mp4Builder.build(
            chapters(4), 4 * CHAPTER_MS, includeChpl = true, cover = ByteArray(20) to 13,
            layout = Layout(extraMoovBoxes = box("mvex", fullBox("trex", 0, 0, ByteArray(20)))),
        )
        for (at in bytes.indices) {
            for (value in listOf(0x00, 0x01, 0x7F, 0x80, 0xFF)) {
                try {
                    parse(bytes.patched(at, byteArrayOf(value.toByte())))
                } catch (_: Mp4ParseException) {
                    // A clear rejection is an acceptable outcome; anything else fails the test.
                }
            }
        }
    }
}
