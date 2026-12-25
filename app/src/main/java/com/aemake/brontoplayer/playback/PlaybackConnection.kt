package com.aemake.brontoplayer.playback

import android.content.ComponentName
import android.content.Context
import android.net.Uri
import android.os.Bundle
import android.util.Log
import androidx.annotation.OptIn
import androidx.core.content.ContextCompat
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.common.util.Util
import androidx.media3.session.MediaController
import androidx.media3.session.SessionCommand
import androidx.media3.session.SessionToken
import com.aemake.brontoplayer.R
import com.aemake.brontoplayer.data.db.BookEntity
import com.aemake.brontoplayer.data.prefs.AppSettings
import com.google.common.util.concurrent.ListenableFuture
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.File

/** Immutable snapshot of playback state surfaced to the UI. */
data class PlayerUiState(
    val isConnected: Boolean = false,
    val bookId: String? = null,
    /** Whether the play/pause control pauses. Unlike "audio is playing", also true while buffering. */
    val showPause: Boolean = false,
    val isBuffering: Boolean = false,
    val positionMs: Long = 0L,
    val durationMs: Long = 0L,
    val speed: Float = 1f,
    val sleep: SleepState = SleepState(),
    /** Non-null when the loaded book failed to play; surfaced to the user. */
    val error: String? = null,
)

/**
 * Client-side bridge to [PlaybackService]. Holds a [MediaController], mirrors its state into
 * a [StateFlow], and exposes intent-style methods used by the ViewModels. Connect/release are
 * tied to the host Activity lifecycle so the service isn't kept bound while the UI is gone.
 * While the host is started, a lost connection is re-established.
 */
@OptIn(UnstableApi::class)
class PlaybackConnection(context: Context, private val settings: Flow<AppSettings>) {

    private val appContext = context.applicationContext
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private var started = false
    private var controller: MediaController? = null
    private var future: ListenableFuture<MediaController>? = null
    private var failedAttempts = 0
    private var positionJob: Job? = null
    private var reconnectJob: Job? = null
    private val pending = ArrayDeque<(MediaController) -> Unit>()

    private val _state = MutableStateFlow(PlayerUiState())
    val state: StateFlow<PlayerUiState> = _state.asStateFlow()

    fun connect() {
        started = true
        failedAttempts = 0
        openConnection()
    }

    fun release() {
        started = false
        pending.clear()
        closeConnection()
    }

    private fun openConnection() {
        if (future != null) return
        val token = SessionToken(appContext, ComponentName(appContext, PlaybackService::class.java))
        val attempt = MediaController.Builder(appContext, token)
            .setListener(controllerListener)
            .buildAsync()
        future = attempt
        attempt.addListener({ onConnectionResult(attempt) }, ContextCompat.getMainExecutor(appContext))
    }

    private fun onConnectionResult(attempt: ListenableFuture<MediaController>) {
        if (attempt !== future) return // Released or replaced in the meantime.
        val connected = try {
            attempt.get()
        } catch (e: Exception) {
            Log.w(TAG, "Could not connect to the playback service", e)
            closeConnection()
            scheduleReconnect()
            return
        }
        failedAttempts = 0
        controller = connected
        connected.addListener(playerListener)
        // Extras present at connection time are not announced through onExtrasChanged.
        applyExtras(connected.sessionExtras)
        syncFromController()
        if (connected.isPlaying) startPolling()
        while (pending.isNotEmpty()) pending.removeFirst().invoke(connected)
    }

    private fun closeConnection() {
        positionJob?.cancel()
        reconnectJob?.cancel()
        val previous = future
        controller?.removeListener(playerListener)
        // Cleared first: releasing notifies onDisconnected, which must not see a live connection.
        controller = null
        future = null
        previous?.let(MediaController::releaseFuture)
        _state.update { it.copy(isConnected = false, showPause = false, isBuffering = false) }
    }

    private fun scheduleReconnect() {
        if (!started) return
        if (failedAttempts >= MAX_RECONNECT_ATTEMPTS) {
            pending.clear()
            return
        }
        failedAttempts++
        reconnectJob = scope.launch {
            delay(RECONNECT_DELAY_MS * failedAttempts)
            openConnection()
        }
    }

    private fun withController(action: (MediaController) -> Unit) {
        val c = controller
        if (c != null) {
            action(c)
            return
        }
        pending.addLast(action)
        // A user action is worth another try after automatic attempts have given up.
        if (started && future == null && reconnectJob?.isActive != true) {
            failedAttempts = 0
            openConnection()
        }
    }

    private fun withLoadedBook(bookId: String, action: (MediaController) -> Unit) = withController { c ->
        if (c.currentMediaItem?.mediaId == bookId) action(c)
    }

    // ----- Commands -----

    /** Plays [book] from where the listener left off. */
    fun playBook(book: BookEntity) = play(book, startPositionMs = null)

    /** Plays [book] from exactly [positionMs]. */
    fun playBookAt(book: BookEntity, positionMs: Long) = play(book, positionMs.coerceAtLeast(0L))

    private fun play(book: BookEntity, startPositionMs: Long?) {
        scope.launch {
            val speed = book.speedOr(settings.first().defaultSpeed)
            withController { c ->
                if (c.currentMediaItem?.mediaId == book.id) {
                    startPositionMs?.let(c::seekTo)
                } else {
                    // Loading at the target position avoids a separate seek, which can be dropped
                    // while a large file is still being prepared.
                    c.setMediaItem(mediaItemFor(book), startPositionMs ?: book.resumePositionMs)
                    c.setPlaybackSpeed(speed)
                }
                Util.handlePlayButtonAction(c)
                refreshPosition()
            }
        }
    }

    private fun mediaItemFor(book: BookEntity): MediaItem {
        val metadata = MediaMetadata.Builder()
            .setTitle(book.title)
            .setArtist(book.author ?: book.narrator)
            .setAlbumTitle(book.album)
            .setIsBrowsable(false)
            .setIsPlayable(true)
            .setMediaType(MediaMetadata.MEDIA_TYPE_AUDIO_BOOK)
            .apply { book.coverPath?.let { setArtworkUri(Uri.fromFile(File(it))) } }
            .build()
        return MediaItem.Builder()
            .setMediaId(book.id)
            .setUri(book.id)
            .setMediaMetadata(metadata)
            .build()
    }

    fun togglePlayPause() = withController { c -> Util.handlePlayPauseButtonAction(c) }

    /** Moves within [bookId] if it is the loaded book; other books are left alone. */
    fun seekTo(bookId: String, positionMs: Long) = withLoadedBook(bookId) { c ->
        c.seekTo(positionMs.coerceAtLeast(0L))
        refreshPosition()
    }

    fun seekBy(bookId: String, deltaMs: Long) = withLoadedBook(bookId) { c ->
        val end = c.duration.takeIf { it > 0L } ?: Long.MAX_VALUE
        c.seekTo((c.currentPosition + deltaMs).coerceIn(0L, end))
        refreshPosition()
    }

    fun setSpeed(bookId: String, speed: Float) = withLoadedBook(bookId) { it.setPlaybackSpeed(speed) }

    /** Stops playback and clears the player if [bookId] is loaded. */
    fun unload(bookId: String) = withLoadedBook(bookId) { c ->
        c.pause()
        c.stop()
        c.clearMediaItems()
    }

    fun setSleepTimer(durationMs: Long, endOfChapter: Boolean) = sendCustom(
        PlaybackCommands.SET_SLEEP_TIMER,
        Bundle().apply {
            putLong(PlaybackCommands.ARG_SLEEP_DURATION_MS, durationMs)
            putBoolean(PlaybackCommands.ARG_SLEEP_END_OF_CHAPTER, endOfChapter)
        },
    )

    fun cancelSleepTimer() = sendCustom(PlaybackCommands.CANCEL_SLEEP_TIMER, Bundle.EMPTY)

    private fun sendCustom(action: String, args: Bundle) = withController { c ->
        c.sendCustomCommand(SessionCommand(action, Bundle.EMPTY), args)
    }

    // ----- State mirroring -----

    private val playerListener = object : Player.Listener {
        override fun onEvents(player: Player, events: Player.Events) {
            syncFromController()
            if (events.contains(Player.EVENT_IS_PLAYING_CHANGED)) {
                if (player.isPlaying) startPolling() else positionJob?.cancel()
            }
        }
    }

    private val controllerListener = object : MediaController.Listener {
        override fun onExtrasChanged(controller: MediaController, extras: Bundle) = applyExtras(extras)

        override fun onDisconnected(controller: MediaController) {
            if (controller !== this@PlaybackConnection.controller) return
            closeConnection()
            scheduleReconnect()
        }
    }

    private fun applyExtras(extras: Bundle) {
        _state.update {
            it.copy(
                sleep = SleepState(
                    active = extras.getBoolean(PlaybackCommands.EXTRA_SLEEP_ACTIVE),
                    remainingMs = extras.getLong(PlaybackCommands.EXTRA_SLEEP_REMAINING_MS),
                    endOfChapter = extras.getBoolean(PlaybackCommands.EXTRA_SLEEP_END_OF_CHAPTER),
                ),
            )
        }
    }

    private fun syncFromController() {
        val c = controller ?: return
        _state.update {
            it.copy(
                isConnected = true,
                bookId = c.currentMediaItem?.mediaId,
                showPause = !Util.shouldShowPlayButton(c),
                isBuffering = c.playWhenReady && c.playbackState == Player.STATE_BUFFERING,
                positionMs = c.currentPosition.coerceAtLeast(0L),
                durationMs = c.duration.coerceAtLeast(0L),
                speed = c.playbackParameters.speed,
                error = c.playerError?.let(::friendlyPlaybackError),
            )
        }
    }

    private fun friendlyPlaybackError(e: PlaybackException): String = when (e.errorCode) {
        PlaybackException.ERROR_CODE_IO_FILE_NOT_FOUND,
        PlaybackException.ERROR_CODE_IO_NO_PERMISSION ->
            appContext.getString(R.string.playback_error_no_access)
        PlaybackException.ERROR_CODE_DECODING_FAILED,
        PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED,
        PlaybackException.ERROR_CODE_DECODER_INIT_FAILED ->
            appContext.getString(R.string.playback_error_unsupported)
        else -> appContext.getString(R.string.playback_error_generic, e.errorCodeName)
    }

    private fun refreshPosition() {
        val c = controller ?: return
        _state.update { it.copy(positionMs = c.currentPosition.coerceAtLeast(0L)) }
    }

    private fun startPolling() {
        positionJob?.cancel()
        positionJob = scope.launch {
            while (isActive) {
                refreshPosition()
                delay(POSITION_POLL_MS)
            }
        }
    }

    private companion object {
        const val TAG = "PlaybackConnection"
        const val POSITION_POLL_MS = 500L
        const val RECONNECT_DELAY_MS = 500L
        const val MAX_RECONNECT_ATTEMPTS = 5
    }
}
