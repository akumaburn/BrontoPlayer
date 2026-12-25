package com.aemake.brontoplayer.playback

import android.util.Log
import com.aemake.brontoplayer.data.repository.ProgressStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Writes listening progress off the main thread, strictly in the order it was recorded, so an older
 * position can never overwrite a newer one or undo a finished mark.
 */
class ProgressRecorder(
    private val store: ProgressStore,
    dispatcher: CoroutineDispatcher = Dispatchers.IO,
) {
    private val writes = Channel<suspend () -> Unit>(Channel.UNLIMITED)

    // Not tied to the service's scope: writes that are already queued must outlive it.
    private val worker = CoroutineScope(SupervisorJob() + dispatcher).launch {
        for (write in writes) runWrite(write)
    }

    fun savePosition(bookId: String, positionMs: Long, chapterIndex: Int) =
        enqueue { store.saveProgress(bookId, positionMs, chapterIndex) }

    fun markCompleted(bookId: String) = enqueue { store.markCompleted(bookId) }

    fun markInProgress(bookId: String) = enqueue { store.setFinished(bookId, false) }

    /** Stops accepting writes and blocks until the queued ones are on disk. */
    fun close() {
        writes.close()
        val drained = runBlocking { withTimeoutOrNull(CLOSE_TIMEOUT_MS) { worker.join() } }
        if (drained == null) Log.w(TAG, "Progress is still being written after $CLOSE_TIMEOUT_MS ms")
    }

    private fun enqueue(write: suspend () -> Unit) {
        writes.trySend(write)
    }

    /** A failed write is not retried: the next save records a newer position anyway. */
    private suspend fun runWrite(write: suspend () -> Unit) {
        try {
            write()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "Failed to record progress", e)
        }
    }

    private companion object {
        const val TAG = "ProgressRecorder"
        const val CLOSE_TIMEOUT_MS = 3_000L
    }
}
