package com.aemake.brontoplayer.playback

import com.aemake.brontoplayer.data.repository.ProgressStore
import kotlinx.coroutines.delay
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.IOException
import java.util.Collections

@RunWith(RobolectricTestRunner::class)
class ProgressRecorderTest {

    private class SlowStore(private val delayFor: (Long) -> Long) : ProgressStore {
        val log: MutableList<String> = Collections.synchronizedList(mutableListOf())

        override suspend fun saveProgress(id: String, positionMs: Long, chapterIndex: Int) {
            delay(delayFor(positionMs))
            if (positionMs < 0L) throw IOException("disk full")
            log += "$id@$positionMs"
        }

        override suspend fun markCompleted(id: String) {
            log += "$id completed"
        }

        override suspend fun setFinished(id: String, finished: Boolean) {
            log += "$id finished=$finished"
        }
    }

    @Test
    fun `writes land in the order they were recorded even when earlier ones are slower`() {
        val store = SlowStore { position -> 60L - position }
        val recorder = ProgressRecorder(store)
        recorder.savePosition("a", 10L, 0)
        recorder.savePosition("a", 50L, 0)
        recorder.markCompleted("a")
        recorder.close()
        assertEquals(listOf("a@10", "a@50", "a completed"), store.log)
    }

    @Test
    fun `a failed write does not stop later ones`() {
        val store = SlowStore { 0L }
        val recorder = ProgressRecorder(store)
        recorder.savePosition("a", -1L, 0)
        recorder.savePosition("a", 5L, 0)
        recorder.close()
        assertEquals(listOf("a@5"), store.log)
    }

    @Test
    fun `writes after close are ignored`() {
        val store = SlowStore { 0L }
        val recorder = ProgressRecorder(store)
        recorder.close()
        recorder.savePosition("a", 5L, 0)
        recorder.close()
        assertEquals(emptyList<String>(), store.log)
    }
}
