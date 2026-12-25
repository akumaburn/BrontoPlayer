package com.aemake.brontoplayer.m4b

/** Chapters read from a text track. [complete] is false when later samples had no known start time. */
internal class TextTrackChapters(val chapters: List<RawChapter>, val complete: Boolean)

/** Turns the samples of a chapter text track into chapters: one sample is one title. */
internal class TextTrackReader(private val boxes: BoxReader, private val movieTimescale: Long) {

    /** Shared by all tracks read here; samples may overlap, so the file size does not bound their sum. */
    private var remainingTitleBytes = MAX_TOTAL_TITLE_BYTES

    /**
     * Null when [track] cannot supply chapters.
     *
     * @throws Mp4ParseException if its sample table is damaged.
     */
    fun read(track: Track): TextTrackChapters? {
        val table = SampleTableReader(boxes).read(track.sampleTable ?: return null)
        val times = table.sampleStartTimes()
        val offsets = table.sampleFileOffsets()
        // The first sample always has an offset when any does.
        if (times.values.isEmpty() || offsets.first() == SampleTable.NO_OFFSET) return null

        val timescale = track.header?.timescale?.takeIf { it > 0 } ?: DEFAULT_TIMESCALE
        val shiftMs = track.editShift?.toMs(movieTimescale, timescale) ?: 0L
        val chapters = times.values.mapIndexed { i, time ->
            RawChapter(
                title = readTitle(offsets[i], table.sampleSizes[i]),
                startMs = (scaleToMs(time, timescale) + shiftMs).coerceAtLeast(0),
            )
        }
        return TextTrackChapters(chapters, times.complete)
    }

    /**
     * Decodes one sample: `[u16 textLength][text][optional encoding/style atoms]`. Text is UTF-8
     * unless it starts with a UTF-16 byte order mark. A sample outside the file has a blank title.
     */
    private fun readTitle(offset: Long, size: Long): String {
        if (offset < 0 || size <= 0 || size > boxes.source.size - offset) return ""
        val length = minOf(size, MAX_TITLE_BYTES + 2L, remainingTitleBytes).toInt()
        val raw = boxes.source.readBytes(offset, length)
        remainingTitleBytes -= length
        if (raw.size < 2) return raw.decode(0, raw.size, Charsets.UTF_8)
        val declared = raw.u16(0)
        val textLength = minOf(declared, raw.size - 2)
        val mark = if (textLength >= 2) raw.u16(2) else 0
        val text = when (mark) {
            0xFEFF -> raw.decode(4, textLength - 2, Charsets.UTF_16BE)
            0xFFFE -> raw.decode(4, textLength - 2, Charsets.UTF_16LE)
            else -> raw.decode(2, textLength, Charsets.UTF_8)
        }
        // A cut title may end in the middle of a character, which decodes to the replacement mark.
        return if (textLength < declared) text.trimEnd('\uFFFD') else text
    }

    private companion object {
        const val DEFAULT_TIMESCALE = 1000L
        const val MAX_TITLE_BYTES = 4 * 1024
        const val MAX_TOTAL_TITLE_BYTES = 8L * 1024 * 1024
    }
}
