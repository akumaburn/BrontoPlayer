package com.aemake.brontoplayer.m4b

import com.aemake.brontoplayer.m4b.Mp4Builder.Layout
import com.aemake.brontoplayer.m4b.Mp4Builder.box
import com.aemake.brontoplayer.m4b.Mp4Builder.fullBox
import com.aemake.brontoplayer.m4b.Mp4Builder.mdhd
import com.aemake.brontoplayer.m4b.Mp4Builder.mvhd
import com.aemake.brontoplayer.m4b.Mp4Builder.u32
import com.aemake.brontoplayer.m4b.Mp4Builder.u64
import org.junit.Assert.assertEquals
import org.junit.Test

class DurationTest {

    private fun duration(layout: Layout) = parse(Mp4Builder.build(chapters(1), 1_000, layout = layout)).durationMs

    // ---- non-fragmented files ----

    @Test
    fun readsVersion1MovieHeader() {
        assertEquals(90_000L, duration(Layout(mvhd = mvhd(duration = 54_000, timescale = 600, version = 1))))
    }

    @Test
    fun allOnesMovieDurationIsUnknownAndFallsBackToAudioTrack() {
        val audio = mdhd(duration = 44_100 * 60, timescale = 44_100)
        assertEquals(60_000L, duration(Layout(mvhd = mvhd(0xFFFFFFFF), audioMdhd = audio)))
        assertEquals(60_000L, duration(Layout(mvhd = mvhd(-1, version = 1), audioMdhd = audio)))
    }

    @Test
    fun zeroMovieDurationFallsBackToAudioTrack() {
        assertEquals(60_000L, duration(Layout(mvhd = mvhd(0), audioMdhd = mdhd(60_000))))
    }

    @Test
    fun durationIsZeroWhenNoHeaderKnowsIt() {
        assertEquals(0L, duration(Layout(mvhd = mvhd(-1, version = 1), audioMdhd = mdhd(-1, version = 1))))
    }

    @Test
    fun truncatedMovieHeaderFallsBackToAudioTrack() {
        assertEquals(60_000L, duration(Layout(mvhd = box("mvhd", ByteArray(6)), audioMdhd = mdhd(60_000))))
    }

    // ---- fragmented files ----

    private fun trex(defaultDuration: Long, trackId: Int = Mp4Builder.AUDIO_TRACK_ID) =
        fullBox("trex", 0, 0, u32(trackId), u32(1), u32(defaultDuration), u32(0), u32(0))

    private fun fragment(trackId: Int, tfhdDefault: Long?, trun: ByteArray): ByteArray {
        val tfhd = if (tfhdDefault == null) {
            fullBox("tfhd", 0, 0, u32(trackId))
        } else {
            // base-data-offset and sample-description-index precede the default duration.
            fullBox("tfhd", 0, 0x00000B, u32(trackId), u64(0), u32(1), u32(tfhdDefault))
        }
        return box("moof", box("traf", tfhd, trun)) + box("mdat", ByteArray(32))
    }

    private fun plainTrun(samples: Long) = fullBox("trun", 0, 0, u32(samples))

    /** data-offset, first-sample-flags, then rows of (duration, size). */
    private fun explicitTrun(durations: List<Long>) = fullBox(
        "trun", 0, 0x000305, u32(durations.size), u32(0), u32(0),
        *durations.map { u32(it) + u32(100) }.toTypedArray(),
    )

    private val audio = Mp4Builder.AUDIO_TRACK_ID

    @Test
    fun sumsFragmentDurationsFromEverySource() {
        val total = duration(
            Layout(
                mvhd = mvhd(0),
                extraMoovBoxes = box("mvex", trex(7, trackId = 9), trex(100)),
                afterMoov = fragment(audio, null, plainTrun(10)) + // trex default: 1000
                    fragment(audio, 50, plainTrun(10)) + // tfhd default: 500
                    fragment(audio, 50, explicitTrun(listOf(11, 22, 33))) + // per sample: 66
                    fragment(9, 1_000, plainTrun(1_000)), // another track
            ),
        )
        assertEquals(1_566L, total)
    }

    @Test
    fun addsFragmentsToTheSamplesInMoov_ignoringPartialHeaders() {
        val stbl = box("stbl", Mp4Builder.u32Table("stts", listOf(10, 1_000), listOf(1, 7)))
        val bytes = Mp4Builder.build(
            chapters(2), 60_000,
            layout = Layout(
                mvhd = mvhd(10_007),
                audioMdhd = mdhd(10_007),
                audioStbl = stbl,
                extraMoovBoxes = box("mvex", trex(0)),
                afterMoov = fragment(audio, 1_000, plainTrun(50)),
            ),
        )
        val meta = parse(bytes)
        assertEquals(60_007L, meta.durationMs)
        // The second chapter starts well past the 10 s that the headers claim.
        assertEquals(listOf(0L, 30_000L), meta.chapters.map { it.startMs })
        assertEquals(60_007L, meta.chapters.last().endMs)
    }

    @Test
    fun movieExtendsHeaderWinsOverFragmentScan() {
        val mehd = fullBox("mehd", 0, 0, u32(77_000))
        val layout = Layout(
            mvhd = mvhd(10_000),
            extraMoovBoxes = box("mvex", mehd, trex(100)),
            afterMoov = fragment(audio, null, plainTrun(10)),
        )
        assertEquals(77_000L, duration(layout))
    }

    @Test
    fun fragmentedHeaderWithoutFragmentsUsesDeclaredDuration() {
        assertEquals(10_000L, duration(Layout(mvhd = mvhd(10_000), extraMoovBoxes = box("mvex", trex(100)))))
    }

    @Test
    fun keepsChaptersPastAnIncompleteFragmentTotal() {
        val layout = Layout(
            mvhd = mvhd(0),
            extraMoovBoxes = box("mvex", trex(1_000)),
            afterMoov = fragment(audio, null, plainTrun(10)) + box("moof", box("traf")), // The second is damaged.
        )
        val meta = parse(Mp4Builder.build(chapters(3), 1_000, layout = layout))
        assertEquals(listOf(0L, 30_000L, 60_000L), meta.chapters.map { it.startMs })
        assertEquals(60_000L, meta.durationMs)
    }

    @Test(timeout = 30_000)
    fun countlessFragmentsDoNotCostTheChapters() {
        val emptyBox = box("moof")
        val boxes = ByteArray(emptyBox.size * 4_100_000) { emptyBox[it % emptyBox.size] }
        val layout = Layout(mvhd = mvhd(0), extraMoovBoxes = box("mvex", trex(1_000)), afterMoov = boxes)
        val meta = parse(Mp4Builder.build(chapters(300), 1_000, layout = layout))
        assertEquals(ChapterSource.TEXT_TRACK, meta.chapterSource)
        assertEquals(300, meta.chapters.size)
    }

    @Test(timeout = 10_000)
    fun absurdFragmentDurationsDoNotOverflow() {
        val huge = fragment(audio, 0xFFFFFFFF, plainTrun(0xFFFFFFFF))
        val total = duration(
            Layout(mvhd = mvhd(0), extraMoovBoxes = box("mvex", trex(0)), afterMoov = huge + huge + huge),
        )
        assertEquals(true, total > 0)
    }
}
