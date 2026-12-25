package com.aemake.brontoplayer.m4b

/** Length of the book. When not [exact], the book lasts at least [ms], which is 0 if nothing is known. */
internal class BookDuration(val ms: Long, val exact: Boolean)

/** Works out how long the book is, given that any single place that states it may be missing or wrong. */
internal class DurationResolver(private val boxes: BoxReader, private val movie: Movie) {

    /** [moovEnd] is where fragments may begin. */
    fun resolve(moovEnd: Long): BookDuration {
        val declaredMs = (movie.header?.durationMs ?: movie.audioTrack?.header?.durationMs) ?: 0L
        val declared = BookDuration(declaredMs, exact = declaredMs > 0)
        val extends = movie.extends ?: return declared
        return fragmentedDuration(extends, moovEnd, declaredMs) ?: declared
    }

    /**
     * In a fragmented file `mvhd` and `mdhd` often cover only the samples inside `moov`, so the
     * duration comes from `mehd` or, without one, from adding up the audio samples everywhere.
     */
    private fun fragmentedDuration(extends: Box, moovEnd: Long, declaredMs: Long): BookDuration? {
        readMovieExtendsDurationMs(extends)?.let { return BookDuration(it, exact = true) }
        val audio = movie.audioTrack ?: return null
        val trackId = audio.id ?: return null
        val timescale = audio.header?.timescale?.takeIf { it > 0 } ?: return null

        val fragments = FragmentDurationReader(boxes, trackId, readDefaultSampleDuration(extends, trackId))
            .read(moovEnd)
        val inMoov = audio.sampleTable?.let { optionalPart { sumSampleDurations(it) } } ?: 0L
        val total = saturatingAdd(inMoov, fragments.duration)
        val totalMs = scaleToMs(total, timescale)
        if (!fragments.complete) return BookDuration(maxOf(totalMs, declaredMs), exact = false)
        return if (total > 0L) BookDuration(totalMs, exact = true) else null
    }

    private fun readMovieExtendsDurationMs(extends: Box): Long? {
        val timescale = movie.header?.timescale?.takeIf { it > 0 } ?: return null
        val mehd = boxes.children(extends).firstOrNull { it.type == "mehd" } ?: return null
        val duration = optionalPart {
            val bytes = boxes.payload(mehd, minBytes = 8, maxBytes = 12)
            if (bytes.u8(0) == 1 && bytes.size == 12) knownDuration64(bytes.u64(4)) else knownDuration32(bytes.u32(4))
        } ?: return null
        return scaleToMs(duration, timescale)
    }

    private fun readDefaultSampleDuration(extends: Box, trackId: Long): Long =
        boxes.children(extends)
            .filter { it.type == "trex" }
            .mapNotNull { optionalPart { boxes.payload(it, minBytes = 16, maxBytes = 16) } }
            .firstOrNull { it.u32(4) == trackId }
            ?.u32(12)
            ?: 0L

    /** Total of the `stts` runs in [stbl], read in slices because an audio table can be long. */
    private fun sumSampleDurations(stbl: Box): Long {
        val stts = boxes.children(stbl).firstOrNull { it.type == "stts" } ?: return 0L
        val declared = boxes.payload(stts, minBytes = 8, maxBytes = 8).u32(4)
        var remaining = minOf(declared, (stts.payloadSize - 8) / STTS_ENTRY_BYTES, MAX_STTS_ENTRIES)
        var position = stts.payloadStart + 8
        var total = 0L
        while (remaining > 0) {
            val count = minOf(remaining, STTS_SLICE_ENTRIES).toInt()
            val bytes = boxes.source.readBytes(position, count * STTS_ENTRY_BYTES)
            for (at in bytes.indices step STTS_ENTRY_BYTES) {
                total = saturatingAdd(total, saturatingMultiply(bytes.u32(at), bytes.u32(at + 4)))
            }
            position += bytes.size
            remaining -= count
        }
        return total
    }

    private companion object {
        const val STTS_ENTRY_BYTES = 8
        const val STTS_SLICE_ENTRIES = 8_192L
        const val MAX_STTS_ENTRIES = 5_000_000L
    }
}
