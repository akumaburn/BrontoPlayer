package com.aemake.brontoplayer.data.io

import android.content.ContentResolver
import android.net.Uri
import android.os.ParcelFileDescriptor
import com.aemake.brontoplayer.m4b.SeekableSource
import java.io.FileInputStream
import java.io.IOException
import java.nio.ByteBuffer

/**
 * [SeekableSource] over an Android content [Uri]. Uses a [java.nio.channels.FileChannel]
 * positioned read so the parser can random-access the file without copying it. Requires a
 * document that resolves to a regular file; streamed documents (pipes) cannot be parsed or
 * seeked and are rejected by [open].
 */
class UriSeekableSource private constructor(
    private val pfd: ParcelFileDescriptor,
    override val size: Long,
) : SeekableSource {

    private val stream = FileInputStream(pfd.fileDescriptor)
    private val channel = stream.channel

    override fun readAt(position: Long, dest: ByteArray, destOffset: Int, length: Int): Int {
        if (position < 0 || position >= size) return -1
        val buffer = ByteBuffer.wrap(dest, destOffset, length)
        return channel.read(buffer, position)
    }

    override fun close() {
        runCatching { channel.close() }
        runCatching { stream.close() }
        runCatching { pfd.close() }
    }

    companion object {
        fun open(resolver: ContentResolver, uri: Uri): UriSeekableSource {
            val pfd = resolver.openFileDescriptor(uri, "r")
                ?: throw IOException("The file could not be opened")
            val size = pfd.statSize
            if (size < 0L) {
                pfd.close()
                throw IOException("This file is streamed from another app. Download it to the device first")
            }
            return UriSeekableSource(pfd, size)
        }
    }
}
