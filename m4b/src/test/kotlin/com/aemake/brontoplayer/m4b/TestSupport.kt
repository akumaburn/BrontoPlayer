package com.aemake.brontoplayer.m4b

internal const val CHAPTER_MS = 30_000L

internal fun chapters(n: Int, titler: (Int) -> String = { "Chapter ${it + 1}" }) =
    (0 until n).map { Mp4Builder.ChapterSpec(titler(it), it * CHAPTER_MS) }

internal fun parse(bytes: ByteArray): M4bMetadata =
    ByteArraySource(bytes).use { Mp4ChapterParser.parse(it) }

/** Offset of the last occurrence of [fourCc] in this file image, or -1. */
internal fun ByteArray.lastIndexOfFourCc(fourCc: String): Int {
    val pattern = ByteArray(4) { fourCc[it].code.toByte() }
    return (size - 4 downTo 0).firstOrNull { i -> (0 until 4).all { this[i + it] == pattern[it] } } ?: -1
}

/** Copy of this file image with [replacement] written at [offset]. */
internal fun ByteArray.patched(offset: Int, replacement: ByteArray): ByteArray =
    copyOf().also { replacement.copyInto(it, offset) }

/** Records how much is read, and pads the end of [data] with virtual zero bytes up to [size]. */
internal class RecordingSource(
    private val data: ByteArray,
    override val size: Long = data.size.toLong(),
) : SeekableSource {
    var totalRead = 0L
        private set
    var largestRead = 0
        private set

    override fun readAt(position: Long, dest: ByteArray, destOffset: Int, length: Int): Int {
        if (position < 0 || position >= size) return -1
        val n = minOf(length.toLong(), size - position).toInt()
        for (i in 0 until n) {
            val at = position + i
            dest[destOffset + i] = if (at < data.size) data[at.toInt()] else 0
        }
        totalRead += n
        largestRead = maxOf(largestRead, n)
        return n
    }

    override fun close() = Unit
}
