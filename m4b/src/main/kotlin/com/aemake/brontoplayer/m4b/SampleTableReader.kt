package com.aemake.brontoplayer.m4b

/**
 * Loads the sample table of a chapter track. Declared entry counts are limited to what the box
 * can hold and to [MAX_CHAPTERS], so a corrupt count cannot cause a large allocation.
 */
internal class SampleTableReader(private val boxes: BoxReader) {

    /**
     * Uses the first table of each kind. Reading repeats would let a small file cause a lot of work.
     *
     * @throws Mp4ParseException if one of the tables is damaged.
     */
    fun read(stbl: Box): SampleTable {
        val tables = HashMap<String, Box>()
        for (box in boxes.children(stbl)) {
            if (box.type in TABLE_TYPES) tables.putIfAbsent(box.type, box)
        }
        return SampleTable(
            timeRuns = tables["stts"]?.let(::readTimeRuns).orEmpty(),
            chunkRuns = tables["stsc"]?.let(::readChunkRuns).orEmpty(),
            chunkOffsets = tables["co64"]?.let(::readLongOffsets)
                ?: tables["stco"]?.let(::readOffsets)
                ?: LongArray(0),
            sampleSizes = tables["stsz"]?.let(::readSampleSizes)
                ?: tables["stz2"]?.let(::readCompactSampleSizes)
                ?: LongArray(0),
        )
    }

    private fun readTimeRuns(stts: Box) = Entries(stts, entryBytes = 8).run {
        List(count) { SampleTable.TimeRun(count = bytes.u32(it * 8), delta = bytes.u32(it * 8 + 4)) }
    }

    private fun readChunkRuns(stsc: Box) = Entries(stsc, entryBytes = 12).run {
        List(count) { SampleTable.ChunkRun(firstChunk = bytes.u32(it * 12), samplesPerChunk = bytes.u32(it * 12 + 4)) }
    }

    private fun readOffsets(stco: Box) = Entries(stco, entryBytes = 4).run { LongArray(count) { bytes.u32(it * 4) } }

    private fun readLongOffsets(co64: Box) = Entries(co64, entryBytes = 8).run { LongArray(count) { bytes.u64(it * 8) } }

    /** The rows of a table whose u32 row count sits at [countAt], directly before the rows. */
    private inner class Entries(box: Box, entryBytes: Int, countAt: Int = 4) {
        val count: Int
        val bytes: ByteArray

        init {
            val start = countAt + 4
            val declared = boxes.payload(box, start, start).u32(countAt)
            count = minOf(declared, (box.payloadSize - start) / entryBytes, MAX_CHAPTERS.toLong()).toInt()
            bytes = boxes.source.readBytes(box.payloadStart + start, count * entryBytes)
        }
    }

    private fun readSampleSizes(stsz: Box): LongArray {
        val header = boxes.payload(stsz, minBytes = 12, maxBytes = 12)
        val uniform = header.u32(4)
        if (uniform == 0L) {
            return Entries(stsz, entryBytes = 4, countAt = 8).run { LongArray(count) { bytes.u32(it * 4) } }
        }
        // No table backs a uniform count, but the samples themselves have to fit in the file.
        val count = minOf(header.u32(8), boxes.source.size / uniform, MAX_CHAPTERS.toLong()).toInt()
        return LongArray(count) { uniform }
    }

    private fun readCompactSampleSizes(stz2: Box): LongArray {
        val header = boxes.payload(stz2, minBytes = 12, maxBytes = 12)
        val fieldBits = header.u8(7)
        if (fieldBits != 4 && fieldBits != 8 && fieldBits != 16) {
            throw Mp4ParseException("Unsupported stz2 field size $fieldBits")
        }
        // Capping the bytes first keeps the bit count below from overflowing.
        val available = minOf(stz2.payloadSize - 12, MAX_CHAPTERS * 2L)
        val count = minOf(header.u32(8), available * 8 / fieldBits, MAX_CHAPTERS.toLong()).toInt()
        val bytes = boxes.source.readBytes(stz2.payloadStart + 12, (count * fieldBits + 7) / 8)
        return LongArray(count) { i ->
            when (fieldBits) {
                16 -> bytes.u16(i * 2)
                8 -> bytes.u8(i)
                else -> bytes.u8(i / 2).let { if (i % 2 == 0) it ushr 4 else it and 0x0F }
            }.toLong()
        }
    }

    private companion object {
        val TABLE_TYPES = setOf("stts", "stsc", "stco", "co64", "stsz", "stz2")
    }
}
