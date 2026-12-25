package com.aemake.brontoplayer.m4b

/** Upper bound for converted times; leaves headroom to add a few of them without overflow. */
private const val MAX_MS = Long.MAX_VALUE / 8

/**
 * Timescale and duration from an `mvhd` or `mdhd` box, which share this layout.
 * [duration] is null when the file does not know it.
 */
internal class TimeHeader(val timescale: Long, val duration: Long?) {

    val durationMs: Long?
        get() = if (timescale > 0 && duration != null) scaleToMs(duration, timescale) else null

    companion object {
        private const val V0_BYTES = 20
        private const val V1_BYTES = 32

        fun read(boxes: BoxReader, box: Box): TimeHeader {
            val bytes = boxes.payload(box, V0_BYTES, V1_BYTES)
            if (bytes.u8(0) != 1) return TimeHeader(bytes.u32(12), knownDuration32(bytes.u32(16)))
            if (bytes.size < V1_BYTES) throw Mp4ParseException("Truncated '${box.type}' box")
            return TimeHeader(bytes.u32(20), knownDuration64(bytes.u64(24)))
        }
    }
}

/** Null for zero and for all ones, both of which mean the writer did not know the duration. */
internal fun knownDuration32(value: Long): Long? = value.takeIf { it in 1 until 0xFFFF_FFFFL }

/** 64-bit form of [knownDuration32]; anything with the top bit set is equally unusable. */
internal fun knownDuration64(value: Long): Long? = value.takeIf { it > 0 }

/** Scales a non-negative, timescale-relative value to milliseconds, saturating instead of overflowing. */
internal fun scaleToMs(value: Long, timescale: Long): Long {
    val whole = value / timescale
    if (whole >= MAX_MS / 1000) return MAX_MS
    return whole * 1000 + value % timescale * 1000 / timescale
}

/** Sum of two non-negative values, capped at [Long.MAX_VALUE]. */
internal fun saturatingAdd(a: Long, b: Long): Long = if (a > Long.MAX_VALUE - b) Long.MAX_VALUE else a + b

/** Product of two non-negative values, capped at [Long.MAX_VALUE]. */
internal fun saturatingMultiply(a: Long, b: Long): Long =
    if (b != 0L && a > Long.MAX_VALUE / b) Long.MAX_VALUE else a * b
