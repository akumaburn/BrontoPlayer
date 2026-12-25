package com.aemake.brontoplayer.m4b

/** Location of one MP4 box. [payloadStart] and [end] are absolute file offsets. */
internal class Box(val type: String, val payloadStart: Long, val end: Long) {
    val payloadSize: Long get() = end - payloadStart
}

/**
 * Walks the box tree directly in the file. Only headers are read while walking; payloads are
 * loaded individually, always with an upper bound, so memory use does not depend on the sizes
 * a file declares.
 *
 * The number of boxes visited over the reader's lifetime is capped. Once [exhausted], every
 * walk ends early, which bounds the time a file made of countless tiny boxes can take.
 */
internal class BoxReader(source: SeekableSource) {

    val source: SeekableSource = BufferedSource(source)

    private var remainingBoxes = MAX_BOXES
    private val header = ByteArray(LARGE_HEADER_BYTES)

    val exhausted: Boolean get() = remainingBoxes <= 0

    /**
     * Boxes at file level, beginning at [from]. The last one may claim to extend past the end
     * of a truncated file; [payload] and callers that descend into it must check [fits].
     */
    fun topLevel(from: Long = 0): Sequence<Box> = walk(from, source.size, allowOverrun = true)

    /** Child boxes of [parent], beginning [skip] bytes into its payload. Stops at the first inconsistency. */
    fun children(parent: Box, skip: Int = 0): Sequence<Box> =
        walk(parent.payloadStart + skip, parent.end, allowOverrun = false)

    fun fits(box: Box): Boolean = box.end <= source.size

    /**
     * Reads the payload of [box], at most [maxBytes] of it.
     *
     * @throws Mp4ParseException if the payload is shorter than [minBytes] or lies outside the file.
     */
    fun payload(box: Box, minBytes: Int, maxBytes: Int): ByteArray {
        if (!fits(box)) throw Mp4ParseException("'${box.type}' box extends past the end of the file")
        if (box.payloadSize < minBytes) {
            throw Mp4ParseException("'${box.type}' box is too short (${box.payloadSize} bytes)")
        }
        return source.readBytes(box.payloadStart, minOf(box.payloadSize, maxBytes.toLong()).toInt())
    }

    private fun walk(start: Long, end: Long, allowOverrun: Boolean): Sequence<Box> = sequence {
        var position = start
        while (end - position >= HEADER_BYTES && !exhausted) {
            remainingBoxes--
            val box = readHeader(position, end) ?: break
            if (box.end > end && !allowOverrun) break
            yield(box)
            position = box.end
        }
    }

    /** Null when the header is cut off or declares a size smaller than itself. */
    private fun readHeader(position: Long, parentEnd: Long): Box? {
        source.readFully(position, header, 0, HEADER_BYTES)
        val type = header.fourCc(4)
        var headerSize = HEADER_BYTES
        val size = when (val declared = header.u32(0)) {
            SIZE_TO_END -> parentEnd - position
            SIZE_IS_64_BIT -> {
                if (parentEnd - position < LARGE_HEADER_BYTES) return null
                source.readFully(position + HEADER_BYTES, header, HEADER_BYTES, 8)
                headerSize = LARGE_HEADER_BYTES
                header.u64(HEADER_BYTES)
            }
            else -> declared
        }
        if (size < headerSize) return null
        return Box(type, position + headerSize, saturatingAdd(position, size))
    }

    private companion object {
        const val HEADER_BYTES = 8
        const val LARGE_HEADER_BYTES = 16
        const val SIZE_TO_END = 0L
        const val SIZE_IS_64_BIT = 1L

        /** Leaves room for fragmented files, which hold several boxes per second of audio. */
        const val MAX_BOXES = 4_000_000
    }
}

/**
 * Runs [read] for a part of the file the book can do without, yielding null if that part is
 * damaged. I/O failures are not damage and still propagate.
 */
internal inline fun <T> optionalPart(read: () -> T): T? =
    try {
        read()
    } catch (_: Mp4ParseException) {
        null
    }
