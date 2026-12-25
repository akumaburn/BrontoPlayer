package com.aemake.brontoplayer.m4b

/** Adds up the sample durations of one track over all top-level `moof` boxes. */
internal class FragmentDurationReader(
    private val boxes: BoxReader,
    private val trackId: Long,
    /** Applies where neither the sample nor its fragment states a duration (`trex`). */
    private val defaultSampleDuration: Long,
) {
    /** [duration] is in the track's timescale. [complete] is false when some fragments could not be read. */
    class Result(val duration: Long, val complete: Boolean)

    private var remainingRunBytes = MAX_TOTAL_RUN_BYTES

    fun read(from: Long): Result {
        var total = 0L
        var damaged = false
        for (moof in boxes.topLevel(from).filter { it.type == "moof" }) {
            val duration = optionalPart { fragmentDuration(moof) }
            if (duration == null) damaged = true else total = saturatingAdd(total, duration)
            if (remainingRunBytes <= 0) break
        }
        return Result(total, complete = !damaged && !boxes.exhausted && remainingRunBytes > 0)
    }

    private fun fragmentDuration(moof: Box): Long {
        if (!boxes.fits(moof)) throw Mp4ParseException("'moof' box extends past the end of the file")
        return boxes.children(moof)
            .filter { it.type == "traf" }
            .fold(0L) { total, traf -> saturatingAdd(total, trackFragmentDuration(traf)) }
    }

    private fun trackFragmentDuration(traf: Box): Long {
        val tfhd = boxes.children(traf).firstOrNull { it.type == "tfhd" }
            ?: throw Mp4ParseException("'traf' box without 'tfhd'")
        val header = boxes.payload(tfhd, minBytes = 8, maxBytes = MAX_TFHD_BYTES)
        if (header.u32(4) != trackId) return 0L
        val sampleDuration = fragmentSampleDuration(header) ?: defaultSampleDuration
        return boxes.children(traf)
            .filter { it.type == "trun" }
            .fold(0L) { total, trun -> saturatingAdd(total, runDuration(trun, sampleDuration)) }
    }

    private fun fragmentSampleDuration(tfhd: ByteArray): Long? {
        val flags = tfhd.u24(1)
        if (flags and TFHD_DEFAULT_DURATION == 0) return null
        var at = 8
        if (flags and TFHD_BASE_DATA_OFFSET != 0) at += 8
        if (flags and TFHD_DESCRIPTION_INDEX != 0) at += 4
        if (at + 4 > tfhd.size) throw Mp4ParseException("Truncated 'tfhd' box")
        return tfhd.u32(at)
    }

    private fun runDuration(trun: Box, sampleDuration: Long): Long {
        val header = boxes.payload(trun, minBytes = 8, maxBytes = 8)
        val flags = header.u24(1)
        val sampleCount = header.u32(4)
        if (flags and TRUN_SAMPLE_DURATION == 0) return saturatingMultiply(sampleCount, sampleDuration)

        val rowsStart = 8 + 4 * (flags and TRUN_HEADER_FIELDS).countOneBits()
        val rowBytes = 4 * (flags and TRUN_ROW_FIELDS).countOneBits()
        val rowCount = minOf(sampleCount, (trun.payloadSize - rowsStart).coerceAtLeast(0) / rowBytes)
        val runBytes = rowCount * rowBytes
        remainingRunBytes -= runBytes
        if (runBytes > MAX_RUN_BYTES) throw Mp4ParseException("'trun' box is implausibly large ($runBytes bytes)")

        val rows = boxes.source.readBytes(trun.payloadStart + rowsStart, runBytes.toInt())
        // The duration is the first field of each row.
        return (rows.indices step rowBytes).fold(0L) { total, at -> total + rows.u32(at) }
    }

    private companion object {
        const val MAX_TFHD_BYTES = 24
        const val MAX_RUN_BYTES = 8L * 1024 * 1024
        const val MAX_TOTAL_RUN_BYTES = 256L * 1024 * 1024

        const val TFHD_BASE_DATA_OFFSET = 0x01
        const val TFHD_DESCRIPTION_INDEX = 0x02
        const val TFHD_DEFAULT_DURATION = 0x08

        /** data-offset and first-sample-flags, each one u32 before the rows. */
        const val TRUN_HEADER_FIELDS = 0x005
        const val TRUN_SAMPLE_DURATION = 0x100

        /** duration, size, flags and composition offset, each one u32 per row. */
        const val TRUN_ROW_FIELDS = 0xF00
    }
}
