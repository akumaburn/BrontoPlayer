package com.aemake.brontoplayer.playback

import android.content.Context
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.Timeline
import androidx.media3.common.util.Util
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.test.utils.ExoPlayerTestRunner
import androidx.media3.test.utils.FakeClock
import androidx.media3.test.utils.FakeMediaSource
import androidx.media3.test.utils.FakeTimeline
import androidx.media3.test.utils.TestExoPlayerBuilder
import androidx.media3.test.utils.robolectric.TestPlayerRunHelper
import androidx.test.core.app.ApplicationProvider
import com.aemake.brontoplayer.data.db.ChapterEntity
import com.aemake.brontoplayer.data.repository.ProgressStore
import com.aemake.brontoplayer.testChapters
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.util.Collections

/** Drives a real ExoPlayer over fake media to check the audiobook behavior attached to it. */
@RunWith(RobolectricTestRunner::class)
class PlaybackBehaviorTest {

    private class FakeStore : ProgressStore {
        val position: MutableMap<String, Long> = Collections.synchronizedMap(mutableMapOf())
        val finished: MutableMap<String, Boolean> = Collections.synchronizedMap(mutableMapOf())

        override suspend fun saveProgress(id: String, positionMs: Long, chapterIndex: Int) {
            position[id] = positionMs
        }

        override suspend fun markCompleted(id: String) {
            position[id] = 0L
            finished[id] = true
        }

        override suspend fun setFinished(id: String, finished: Boolean) {
            this.finished[id] = finished
        }
    }

    private val books = object : BookSource {
        override suspend fun getChapters(id: String): List<ChapterEntity> =
            testChapters(id, 0L, 10_000L, 20_000L, endMs = DURATION_MS)

        override suspend fun extendDuration(id: String, durationMs: Long) = false
    }

    private lateinit var player: ExoPlayer
    private lateinit var tracker: BookPlaybackTracker
    private lateinit var recorder: ProgressRecorder
    private lateinit var sleepTimer: SleepTimer
    private val store = FakeStore()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var sleepState = SleepState()

    @Before
    fun setUp() {
        player = TestExoPlayerBuilder(ApplicationProvider.getApplicationContext<Context>())
            .setClock(FakeClock(/* isAutoAdvancing = */ true))
            .build()
        recorder = ProgressRecorder(store)
        tracker = BookPlaybackTracker(player, books, recorder, scope).apply { autoRewindMs = 5_000L }
        sleepTimer = SleepTimer(player, scope, { tracker.chapters }, tracker::pauseForSleep) { sleepState = it }
        player.addListener(tracker)
        player.addListener(sleepTimer)
    }

    @After
    fun tearDown() {
        scope.cancel()
        player.release()
        recorder.close()
    }

    private fun source(id: String): MediaSource {
        val window = FakeTimeline.TimelineWindowDefinition.Builder()
            .setDurationUs(DURATION_MS * 1000L)
            .setWindowPositionInFirstPeriodUs(0L)
            .setSeekable(true)
            .setMediaItem(MediaItem.Builder().setMediaId(id).setUri("asset:///$id").build())
            .build()
        val timeline: Timeline = FakeTimeline(window)
        return FakeMediaSource(timeline, ExoPlayerTestRunner.AUDIO_FORMAT)
    }

    private fun load(id: String, positionMs: Long = 0L) {
        player.setMediaSource(source(id), positionMs)
        player.prepare()
        TestPlayerRunHelper.runUntilPlaybackState(player, Player.STATE_READY)
    }

    private fun settle() = TestPlayerRunHelper.runUntilPendingCommandsAreFullyHandled(player)

    @Test
    fun `resuming after a pause rewinds a little`() {
        load("a", 15_000L)
        player.play()
        player.pause()
        val pausedAt = player.currentPosition
        player.play()
        assertEquals(pausedAt - 5_000L, player.currentPosition)
    }

    @Test
    fun `a chapter chosen while paused starts exactly at the chapter`() {
        load("a", 15_000L)
        player.play()
        player.pause()
        player.seekTo(20_000L)
        player.play()
        assertEquals(20_000L, player.currentPosition)
    }

    @Test
    fun `a pause in one book does not rewind the next`() {
        load("a", 15_000L)
        player.play()
        player.pause()
        load("b", 12_000L)
        player.play()
        assertEquals(12_000L, player.currentPosition)
    }

    @Test
    fun `waking from the sleep timer does not rewind but the following pause does`() {
        load("a", 15_000L)
        player.play()
        tracker.pauseForSleep()
        val sleptAt = player.currentPosition
        player.play()
        assertEquals(sleptAt, player.currentPosition)

        player.pause()
        tracker.pauseForSleep() // Fires while already paused, so it must not affect later pauses.
        val pausedAt = player.currentPosition
        player.play()
        assertEquals(pausedAt - 5_000L, player.currentPosition)
    }

    @Test
    fun `reaching the end leaves the book finished at its start`() {
        load("a", 29_000L)
        player.play()
        TestPlayerRunHelper.runUntilPlaybackState(player, Player.STATE_ENDED)
        settle()
        tracker.saveProgress()
        recorder.close()
        assertEquals(true, store.finished["a"])
        assertEquals(0L, store.position["a"])
        assertFalse(player.playWhenReady)
    }

    @Test
    fun `replaying a finished book clears the finished mark`() {
        load("a", 29_000L)
        player.play()
        TestPlayerRunHelper.runUntilPlaybackState(player, Player.STATE_ENDED)
        Util.handlePlayButtonAction(player)
        TestPlayerRunHelper.runUntilPlaybackState(player, Player.STATE_READY)
        assertTrue(player.currentPosition < 5_000L)
        recorder.close()
        assertEquals(false, store.finished["a"])
    }

    @Test
    fun `a position chosen in a finished book is kept`() {
        load("a", 29_000L)
        player.play()
        TestPlayerRunHelper.runUntilPlaybackState(player, Player.STATE_ENDED)
        player.seekTo(20_000L)
        settle()
        recorder.close()
        assertEquals(20_000L, store.position["a"])
        assertEquals(false, store.finished["a"])
    }

    @Test
    fun `end of chapter in the last chapter lets the book finish`() {
        load("a", 29_000L)
        sleepTimer.startEndOfChapter()
        player.play()
        TestPlayerRunHelper.runUntilPlaybackState(player, Player.STATE_ENDED)
        settle()
        recorder.close()
        assertEquals(true, store.finished["a"])
        assertFalse(player.playWhenReady)
        assertFalse(sleepState.active)
    }

    @Test
    fun `switching books saves where the outgoing one stopped`() {
        load("a", 4_000L)
        TestPlayerRunHelper.playUntilPosition(player, 0, 7_000L)
        val stoppedAt = player.currentPosition
        assertTrue("played on from the start position", stoppedAt > 6_000L)
        load("b", 12_000L)
        recorder.close()
        assertEquals(stoppedAt, store.position["a"])
        assertEquals(12_000L, store.position["b"])
    }

    @Test
    fun `switching away from an ended book keeps it at its start`() {
        load("a", 29_000L)
        player.play()
        TestPlayerRunHelper.runUntilPlaybackState(player, Player.STATE_ENDED)
        load("b")
        recorder.close()
        assertEquals(0L, store.position["a"])
        assertEquals(true, store.finished["a"])
    }

    @Test
    fun `next and previous move by chapter instead of leaving the book`() {
        load("a", 15_000L)
        val session = ChapterSkippingPlayer(player) { tracker.chapters }
        assertTrue(session.isCommandAvailable(Player.COMMAND_SEEK_TO_NEXT))
        session.seekToPrevious()
        assertEquals(10_000L, player.currentPosition)
        session.seekToNext()
        assertEquals(20_000L, player.currentPosition)
        session.seekToNext()
        assertEquals("nothing follows the last chapter", 20_000L, player.currentPosition)
        session.seekTo(3_000L)
        assertEquals(3_000L, player.currentPosition)
    }

    @Test
    fun `next and previous use the seek intervals without chapters`() {
        load("a", 15_000L)
        player.setSeekBackIncrementMs(10_000L)
        player.setSeekForwardIncrementMs(30_000L)
        val session = ChapterSkippingPlayer(player) { emptyList() }
        session.seekToPreviousMediaItem()
        assertEquals(5_000L, player.currentPosition)
        session.seekToNextMediaItem()
        assertTrue("stays within the book", player.currentPosition in DURATION_MS - 1..DURATION_MS)
    }

    @Test
    fun `unloading cancels the sleep timer`() {
        load("a")
        sleepTimer.startEndOfChapter()
        assertTrue(sleepState.active && sleepState.endOfChapter)
        player.stop()
        player.clearMediaItems()
        assertFalse(sleepState.active)
        assertEquals(C.INDEX_UNSET, player.nextMediaItemIndex)
    }

    private companion object {
        const val DURATION_MS = 30_000L
    }
}
