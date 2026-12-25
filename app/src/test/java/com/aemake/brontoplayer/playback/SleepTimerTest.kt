package com.aemake.brontoplayer.playback

import android.os.Looper
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.SimpleBasePlayer
import com.aemake.brontoplayer.data.db.ChapterEntity
import com.aemake.brontoplayer.testChapters
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class SleepTimerTest {

    /** A player whose position is driven by the test's virtual clock. */
    private class ClockPlayer(private val test: TestScope, startMs: Long, private val speed: Float) :
        SimpleBasePlayer(Looper.getMainLooper()) {
        private var playing = true
        private var anchorMs = startMs
        private var anchorTime = test.currentTime

        private fun position() = positionSupplier().get()

        /** Keeps following this moment's anchor, so a state still knows its position after a later seek. */
        private fun positionSupplier(): PositionSupplier {
            val (startMs, startTime, moving) = Triple(anchorMs, anchorTime, playing)
            return PositionSupplier { if (moving) startMs + ((test.currentTime - startTime) * speed).toLong() else startMs }
        }

        private fun anchor(positionMs: Long) {
            anchorMs = positionMs
            anchorTime = test.currentTime
        }

        override fun getState(): State = State.Builder()
            .setAvailableCommands(Player.Commands.Builder().addAllCommands().build())
            .setPlaylist(listOf(MediaItemData.Builder("a").setMediaItem(MediaItem.EMPTY).setDurationUs(30_000_000L).build()))
            .setPlaybackState(Player.STATE_READY)
            .setPlayWhenReady(playing, Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST)
            .setPlaybackParameters(PlaybackParameters(speed))
            .setContentPositionMs(positionSupplier())
            .build()

        override fun handleSetPlayWhenReady(playWhenReady: Boolean): ListenableFuture<*> {
            anchor(position())
            playing = playWhenReady
            return Futures.immediateVoidFuture()
        }

        override fun handleSeek(mediaItemIndex: Int, positionMs: Long, seekCommand: Int): ListenableFuture<*> {
            anchor(positionMs)
            return Futures.immediateVoidFuture()
        }
    }

    private val chapters = testChapters("a", 0L, 10_000L, 20_000L, endMs = 30_000L)

    private fun TestScope.timer(player: Player, chapters: () -> List<ChapterEntity>) =
        SleepTimer(player, backgroundScope, chapters, player::pause) { state = it }.also(player::addListener)

    private var state = SleepState()

    @Test
    fun `end of chapter stops at the chapter end at every speed`() = runTest {
        for (speed in listOf(0.5f, 1f, 1.7f, 3f)) {
            val player = ClockPlayer(this, startMs = 2_345L, speed = speed)
            timer(player) { chapters }.startEndOfChapter()
            advanceTimeBy(60_000L)
            assertFalse("still playing at ${speed}x", player.playWhenReady)
            assertTrue("stopped at ${player.currentPosition} at ${speed}x", player.currentPosition in 10_000L..10_100L)
            assertFalse(state.active)
        }
    }

    @Test
    fun `end of chapter follows a seek into another chapter`() = runTest {
        val player = ClockPlayer(this, startMs = 0L, speed = 1f)
        timer(player) { chapters }.startEndOfChapter()
        advanceTimeBy(1_000L)
        player.seekTo(15_000L)
        advanceTimeBy(60_000L)
        assertTrue("stopped at ${player.currentPosition}", player.currentPosition in 20_000L..20_100L)
    }

    @Test
    fun `a short rewind into the previous chapter keeps the target`() = runTest {
        val player = ClockPlayer(this, startMs = 12_000L, speed = 1f)
        timer(player) { chapters }.startEndOfChapter()
        advanceTimeBy(500L)
        player.seekTo(7_500L)
        advanceTimeBy(60_000L)
        assertTrue("stopped at ${player.currentPosition}", player.currentPosition in 20_000L..20_100L)
    }

    @Test
    fun `end of chapter waits for chapters to load`() = runTest {
        var loaded = emptyList<ChapterEntity>()
        val player = ClockPlayer(this, startMs = 0L, speed = 1f)
        timer(player) { loaded }.startEndOfChapter()
        advanceTimeBy(2_000L)
        loaded = chapters
        advanceTimeBy(60_000L)
        assertTrue("stopped at ${player.currentPosition}", player.currentPosition in 10_000L..10_100L)
    }

    @Test
    fun `countdown only runs while playing`() = runTest {
        val player = ClockPlayer(this, startMs = 0L, speed = 1f)
        timer(player) { chapters }.startCountdown(5_000L)
        advanceTimeBy(2_500L)
        player.pause()
        advanceTimeBy(10_000L)
        assertTrue(state.active)
        assertEquals(3_000L, state.remainingMs)
        player.play()
        advanceTimeBy(4_000L)
        assertFalse(player.playWhenReady)
        assertFalse(state.active)
    }

    @Test
    fun `cancelling lets playback continue`() = runTest {
        val player = ClockPlayer(this, startMs = 0L, speed = 1f)
        val timer = timer(player) { chapters }
        timer.startCountdown(5_000L)
        advanceTimeBy(1_000L)
        timer.cancel()
        advanceTimeBy(10_000L)
        assertTrue(player.playWhenReady)
        assertFalse(state.active)
    }
}
