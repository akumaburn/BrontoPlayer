package com.aemake.brontoplayer.data.repository

import android.util.Log
import java.io.File
import java.io.IOException
import java.util.UUID

/** Stores cover art extracted from audiobooks as files under [dir]. */
class CoverStore(private val dir: File) {

    /**
     * Saves [bytes] and returns the file's path, or null if it can't be stored. The path is always
     * new, so a replaced cover is loaded again instead of served from an image cache.
     */
    fun save(bytes: ByteArray): String? = try {
        if (!dir.isDirectory && !dir.mkdirs()) throw IOException("Could not create $dir")
        val file = File(dir, "${UUID.randomUUID()}.img")
        file.writeBytes(bytes)
        file.absolutePath
    } catch (e: IOException) {
        Log.w(TAG, "Could not store cover art", e)
        null
    }

    fun delete(path: String) {
        val file = File(path)
        if (file.exists() && !file.delete()) Log.w(TAG, "Could not delete cover $path")
    }

    private companion object {
        const val TAG = "CoverStore"
    }
}
