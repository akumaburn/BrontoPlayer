package com.aemake.brontoplayer.m4b

private const val MAX_CHPL_BYTES = 8 * 1024 * 1024

/** An entry is at least a u64 start time and a u8 title length. */
private const val MIN_ENTRY_BYTES = 9

/** `chpl` start times are in units of 100 nanoseconds. */
private const val UNITS_PER_MS = 10_000L

/**
 * Reads a Nero `chpl` box. Entries are `[u64 start][u8 titleLength][title]`; the count before
 * them has three encodings, see [chplHeader].
 */
internal fun readNeroChapters(boxes: BoxReader, chpl: Box): List<RawChapter> {
    val bytes = boxes.payload(chpl, minBytes = 5, maxBytes = MAX_CHPL_BYTES)
    val header = chplHeader(bytes, chpl.payloadSize)
    val chapters = ArrayList<RawChapter>()
    var at = header.entriesStart
    var remaining = minOf(header.count, MAX_CHAPTERS.toLong())
    while (remaining > 0 && at + MIN_ENTRY_BYTES <= bytes.size) {
        val start = bytes.u64(at)
        val titleStart = at + MIN_ENTRY_BYTES
        val titleLength = minOf(bytes.u8(at + 8), bytes.size - titleStart)
        // A start time with the top bit set is damage, not a real position.
        if (start >= 0) {
            chapters.add(RawChapter(bytes.decode(titleStart, titleLength, Charsets.UTF_8), start / UNITS_PER_MS))
        }
        at = titleStart + titleLength
        remaining--
    }
    return chapters
}

private class ChplHeader(val count: Long, val entriesStart: Int)

/**
 * Layouts after the version and flags:
 *  - version 0: u8 count;
 *  - version 1, ffmpeg: reserved(4), u8 count, so its writer stops at 255 chapters;
 *  - version 1, mp4v2: reserved(1), u32 count.
 *
 * The version 1 layouts put the entries at the same place and agree while the count fits one
 * byte. The 32-bit reading is used whenever that many entries can fit in the box.
 */
private fun chplHeader(bytes: ByteArray, payloadSize: Long): ChplHeader {
    if (bytes.u8(0) == 0) return ChplHeader(bytes.u8(4).toLong(), entriesStart = 5)
    val entriesStart = 9
    if (bytes.size < entriesStart) throw Mp4ParseException("Truncated 'chpl' box")
    val wideCount = bytes.u32(5)
    val fits = wideCount * MIN_ENTRY_BYTES <= payloadSize - entriesStart
    return ChplHeader(if (fits) wideCount else bytes.u8(8).toLong(), entriesStart)
}
