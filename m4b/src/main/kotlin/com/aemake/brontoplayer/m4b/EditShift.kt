package com.aemake.brontoplayer.m4b

/**
 * How a track's edit list moves its samples on the movie timeline: leading empty edits delay
 * them by [emptyDuration] (movie timescale), and the first real edit starts playing at
 * [mediaStart] (track timescale).
 */
internal class EditShift(private val emptyDuration: Long, private val mediaStart: Long) {

    /** Offset to add to a sample's own start time. Negative when the edit skips the start of the media. */
    fun toMs(movieTimescale: Long, mediaTimescale: Long): Long {
        val delay = if (movieTimescale > 0) scaleToMs(emptyDuration, movieTimescale) else 0L
        return delay - scaleToMs(mediaStart, mediaTimescale)
    }
}

/** Longer lists only matter past the first real edit, which this comfortably covers. */
private const val MAX_EDITS = 1024
private const val ENTRIES_START = 8

internal fun readEditShift(boxes: BoxReader, edts: Box): EditShift? {
    val elst = boxes.children(edts).firstOrNull { it.type == "elst" } ?: return null
    val bytes = boxes.payload(elst, ENTRIES_START, ENTRIES_START + MAX_EDITS * 20)
    val wide = bytes.u8(0) == 1
    val entryBytes = if (wide) 20 else 12
    val count = minOf(bytes.u32(4), ((bytes.size - ENTRIES_START) / entryBytes).toLong()).toInt()

    var emptyDuration = 0L
    for (i in 0 until count) {
        val at = ENTRIES_START + i * entryBytes
        val duration = if (wide) bytes.u64(at).coerceAtLeast(0) else bytes.u32(at)
        val mediaTime = if (wide) bytes.u64(at + 8) else bytes.i32(at + 4).toLong()
        // A media time of -1 marks an empty edit.
        if (mediaTime >= 0) return EditShift(emptyDuration, mediaTime)
        emptyDuration = saturatingAdd(emptyDuration, duration)
    }
    return EditShift(emptyDuration, mediaStart = 0)
}
