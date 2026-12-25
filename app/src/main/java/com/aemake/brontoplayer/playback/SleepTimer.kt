package com.aemake.brontoplayer.playback

import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import com.aemake.brontoplayer.data.db.ChapterEntity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

data class SleepState(
    val active: Boolean = false,
    val remainingMs: Long = 0L,
    val endOfChapter: Boolean = false,
)

/** Pauses [player] after an amount of listening time or at the end of the current chapter. */
class SleepTimer(
    private val player: Player,
    private val scope: CoroutineScope,
    private val chapters: () -> List<ChapterEntity>,
    private val onSleep: () -> Unit,
    private val onStateChanged: (SleepState) -> Unit,
) : Player.Listener {

    private var job: Job? = null

    /** End of the chapter the timer is waiting for; chosen again whenever the listener jumps. */
    private var chapterEndMs: Long? = null

    fun startCountdown(durationMs: Long) = start {
        var remaining = durationMs
        while (remaining > 0L) {
            onStateChanged(SleepState(active = true, remainingMs = remaining))
            delay(TICK_MS)
            if (player.isPlaying) remaining -= TICK_MS
        }
    }

    fun startEndOfChapter() = start {
        onStateChanged(SleepState(active = true, endOfChapter = true))
        while (true) {
            val end = chapterEndMs ?: findChapterEnd().also { chapterEndMs = it }
            val remaining = end?.let { it - player.currentPosition }
            if (remaining != null && remaining <= 0L) break
            delay(pollDelay(remaining))
        }
    }

    fun cancel() {
        job?.cancel()
        job = null
        chapterEndMs = null
        onStateChanged(SleepState())
    }

    override fun onPositionDiscontinuity(
        oldPosition: Player.PositionInfo,
        newPosition: Player.PositionInfo,
        reason: Int,
    ) {
        // Other discontinuities, such as skipped silence, carry on toward the same chapter end. So does
        // a short step back, like the rewind after a pause, even across the start of the chapter.
        val seeked = reason == Player.DISCONTINUITY_REASON_SEEK || reason == Player.DISCONTINUITY_REASON_SEEK_ADJUSTMENT
        val steppedBackMs = oldPosition.positionMs - newPosition.positionMs
        if (seeked && steppedBackMs !in 0L..SHORT_STEP_BACK_MS) chapterEndMs = null
    }

    override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
        chapterEndMs = null
        if (mediaItem == null && job != null) cancel()
    }

    override fun onPlaybackStateChanged(playbackState: Int) {
        // The end of the book also ends its last chapter; there is nothing left to pause.
        if (playbackState == Player.STATE_ENDED && job != null) cancel()
    }

    private fun start(waitForSleep: suspend () -> Unit) {
        cancel()
        job = scope.launch {
            waitForSleep()
            job = null
            onSleep()
            cancel()
        }
    }

    /**
     * Null until the book's chapters are loaded, so the timer never settles on a wrong target, and in
     * the last chapter, where the player reaching the end of the book stops the timer.
     */
    private fun findChapterEnd(): Long? = ChapterNavigator.endAfter(chapters(), player.currentPosition)

    /** Polls more finely as the chapter end approaches so playback stops right at it. */
    private fun pollDelay(remainingMs: Long?): Long {
        if (remainingMs == null || !player.isPlaying) return MAX_POLL_MS
        return (remainingMs / player.playbackParameters.speed).toLong().coerceIn(MIN_POLL_MS, MAX_POLL_MS)
    }

    private companion object {
        const val TICK_MS = 1_000L
        const val MIN_POLL_MS = 20L
        const val MAX_POLL_MS = 250L

        /** Covers the longest auto-rewind setting. */
        const val SHORT_STEP_BACK_MS = 15_000L
    }
}
