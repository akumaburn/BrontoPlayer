package com.aemake.brontoplayer.m4b

/** Decoded sample table of a chapter track. Holds at most [MAX_CHAPTERS] entries per table. */
internal class SampleTable(
    private val timeRuns: List<TimeRun>,
    private val chunkRuns: List<ChunkRun>,
    private val chunkOffsets: LongArray,
    val sampleSizes: LongArray,
) {
    /** [count] consecutive samples lasting [delta] each (`stts`). */
    class TimeRun(val count: Long, val delta: Long)

    /** Chunks from the 1-based [firstChunk] on hold [samplesPerChunk] samples each (`stsc`). */
    class ChunkRun(val firstChunk: Long, val samplesPerChunk: Long)

    /** Start times in media timescale units. [complete] is false when samples without a known time were left out. */
    class StartTimes(val values: LongArray, val complete: Boolean)

    /**
     * Start time of each sample. When `stts` describes too few samples, the first one beyond it
     * still starts where the table ends; the ones after that have no known time.
     */
    fun sampleStartTimes(): StartTimes {
        val times = LongArray(sampleSizes.size)
        var time = 0L
        var sample = 0
        for (run in timeRuns) {
            val runEnd = minOf(sample + run.count, times.size.toLong()).toInt()
            while (sample < runEnd) {
                times[sample++] = time
                time += run.delta
            }
        }
        if (sample == 0) return StartTimes(LongArray(0), complete = false)
        if (sample < times.size) times[sample++] = time
        return StartTimes(times.copyOf(sample), complete = sample == times.size)
    }

    /**
     * Absolute file offset of each sample, or [NO_OFFSET] for samples no chunk contains.
     * Chunk runs only move forward, so the walk visits every chunk at most once.
     */
    fun sampleFileOffsets(): LongArray {
        val offsets = LongArray(sampleSizes.size) { NO_OFFSET }
        val chunkEnd = chunkOffsets.size + 1L
        var chunk = 1L
        var sample = 0
        chunkRuns.forEachIndexed { i, run ->
            chunk = maxOf(chunk, run.firstChunk)
            val nextRunStart = minOf(chunkRuns.getOrNull(i + 1)?.firstChunk ?: chunkEnd, chunkEnd)
            while (chunk < nextRunStart && sample < offsets.size) {
                var offset = chunkOffsets[(chunk - 1).toInt()]
                val samplesEnd = minOf(sample + run.samplesPerChunk, offsets.size.toLong()).toInt()
                while (sample < samplesEnd) {
                    offsets[sample] = offset
                    offset = saturatingAdd(offset, sampleSizes[sample])
                    sample++
                }
                chunk++
            }
        }
        return offsets
    }

    companion object {
        const val NO_OFFSET = -1L
    }
}
