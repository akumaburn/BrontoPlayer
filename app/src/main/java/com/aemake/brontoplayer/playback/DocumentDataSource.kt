package com.aemake.brontoplayer.playback

import android.content.Context
import androidx.annotation.OptIn
import androidx.media3.common.PlaybackException
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSourceException
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.DefaultDataSource

/**
 * Reads book files, reporting a revoked document grant as a permission error. The platform signals
 * it with a [SecurityException], which the player would otherwise treat as an unknown failure.
 */
@OptIn(UnstableApi::class)
class DocumentDataSource private constructor(private val source: DataSource) : DataSource by source {

    override fun open(dataSpec: DataSpec): Long = try {
        source.open(dataSpec)
    } catch (e: SecurityException) {
        throw DataSourceException(e, PlaybackException.ERROR_CODE_IO_NO_PERMISSION)
    }

    // Interface delegation skips Java default methods, so this one is forwarded explicitly.
    override fun getResponseHeaders(): Map<String, List<String>> = source.responseHeaders

    class Factory(context: Context) : DataSource.Factory {
        private val sources = DefaultDataSource.Factory(context)

        override fun createDataSource(): DataSource = DocumentDataSource(sources.createDataSource())
    }
}
