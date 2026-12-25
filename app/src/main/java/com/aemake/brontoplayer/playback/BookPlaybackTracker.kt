package com.aemake.brontoplayer.playback

import android.util.Log
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import com.aemake.brontoplayer.data.db.ChapterEntity
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/** The library data [BookPlaybackTracker] needs about the loaded book. */
interface BookSource {
    suspend fun getChapters(id: String): List<ChapterEntity>

    /** Corrects an understated stored duration; returns whether the book changed. */
    suspend fun extendDuration(id: String, durationMs: Long): Boolean
}

/**
 * Follows the book loaded in [player]: keeps its chapters at hand, records progress, marks it
 * finished at the end, and rewinds slightly when playback resumes after a pause.
 */
@OptIn(UnstableApi::class)
class BookPlaybackTracker(
    private val player: Player,
    private val books: BookSource,
    private val recorder: ProgressRecorder,
    private val scope: CoroutineScope,
) : Player.Listener {

    var autoRewindMs: Long = 0L

    var chapters: List<ChapterEntity> = emptyList()
        private set

    private var bookId: String? = null
    private var chaptersJob: Job? = null

    /** Whether the next start of playback continues from a pause, and so should rewind. */
    private var resumingFromPause = false
    private var pausingForSleep = false

    /** Whether the loaded book played to its end, tracked because the player state moves on first. */
    private var reachedEnd = false

    /** Pauses without arming auto-rewind, so the next session starts exactly where sleep began. */
    fun pauseForSleep() {
        pausingForSleep = player.playWhenReady
        player.pause()
    }

    /** Records the current position. At the end of the book the finished mark takes precedence. */
    fun saveProgress() {
        val id = bookId ?: return
        if (player.mediaItemCount == 0 || player.playbackState == Player.STATE_ENDED) return
        val position = player.currentPosition.coerceAtLeast(0L)
        recorder.savePosition(id, position, ChapterNavigator.indexAt(chapters, position))
    }

    override fun onPositionDiscontinuity(
        oldPosition: Player.PositionInfo,
        newPosition: Player.PositionInfo,
        reason: Int,
    ) {
        val outgoingId = oldPosition.mediaItem?.mediaId
        if (outgoingId != newPosition.mediaItem?.mediaId) {
            // Reported before the item transition, so chapters still belong to the outgoing book.
            if (outgoingId != null && outgoingId == bookId && !reachedEnd) {
                val position = oldPosition.positionMs.coerceAtLeast(0L)
                recorder.savePosition(outgoingId, position, ChapterNavigator.indexAt(chapters, position))
            }
        } else if (reason == Player.DISCONTINUITY_REASON_SEEK || reason == Player.DISCONTINUITY_REASON_SEEK_ADJUSTMENT) {
            // A position chosen while paused is where the listener wants to start, exactly.
            if (!player.playWhenReady) {
                resumingFromPause = false
                // A finished book would start over instead.
                bookId?.let(recorder::markInProgress)
            }
            saveProgress()
        }
    }

    override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
        val id = mediaItem?.mediaId
        if (id == bookId) return
        bookId = id
        resumingFromPause = false
        reachedEnd = false
        chapters = emptyList()
        chaptersJob?.cancel()
        if (id != null) chaptersJob = scope.launch { loadChapters(id) }
    }

    override fun onPlaybackStateChanged(playbackState: Int) {
        reachedEnd = playbackState == Player.STATE_ENDED
        when (playbackState) {
            Player.STATE_READY -> extendDuration()
            Player.STATE_ENDED -> bookId?.let {
                recorder.markCompleted(it)
                // Without this, choosing a new position later would start playing on its own.
                player.pause()
            }
            Player.STATE_BUFFERING, Player.STATE_IDLE -> Unit
        }
    }

    override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
        if (playWhenReady) {
            if (resumingFromPause && autoRewindMs > 0L && player.isCurrentMediaItemSeekable) {
                player.seekTo((player.currentPosition - autoRewindMs).coerceAtLeast(0L))
            }
            resumingFromPause = false
        } else {
            resumingFromPause = !pausingForSleep
            pausingForSleep = false
            saveProgress()
        }
    }

    override fun onIsPlayingChanged(isPlaying: Boolean) {
        if (isPlaying) bookId?.let(recorder::markInProgress) else saveProgress()
    }

    private suspend fun loadChapters(id: String) {
        try {
            chapters = books.getChapters(id)
            saveProgress()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "Could not load chapters", e)
        }
    }

    private fun extendDuration() {
        val id = bookId ?: return
        val duration = player.duration
        if (duration == C.TIME_UNSET || duration <= 0L) return
        scope.launch {
            try {
                if (books.extendDuration(id, duration) && id == bookId) chapters = books.getChapters(id)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "Could not update the book's duration", e)
            }
        }
    }

    private companion object {
        const val TAG = "BookPlaybackTracker"
    }
}
