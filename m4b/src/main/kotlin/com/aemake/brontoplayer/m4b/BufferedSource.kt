package com.aemake.brontoplayer.m4b

/**
 * Read-ahead window over [delegate]. Box headers and chapter titles are tiny and mostly
 * adjacent, so serving them from one window keeps the number of underlying reads low.
 * Reads at least as large as the window bypass it.
 */
internal class BufferedSource(private val delegate: SeekableSource) : SeekableSource {

    override val size: Long = delegate.size

    private val window = ByteArray(WINDOW_BYTES)
    private var windowStart = 0L
    private var windowLength = 0

    override fun readAt(position: Long, dest: ByteArray, destOffset: Int, length: Int): Int {
        if (length >= WINDOW_BYTES) return delegate.readAt(position, dest, destOffset, length)
        if (position < 0 || position >= size) return -1
        if (position < windowStart || position >= windowStart + windowLength) {
            fillWindow(position)
            if (windowLength <= 0) return -1
        }
        val from = (position - windowStart).toInt()
        val count = minOf(length, windowLength - from)
        System.arraycopy(window, from, dest, destOffset, count)
        return count
    }

    private fun fillWindow(position: Long) {
        windowLength = 0
        val count = delegate.readAt(position, window, 0, WINDOW_BYTES)
        windowStart = position
        windowLength = count.coerceAtLeast(0)
    }

    override fun close() = delegate.close()

    private companion object {
        const val WINDOW_BYTES = 8 * 1024
    }
}
