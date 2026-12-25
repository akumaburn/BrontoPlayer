package com.aemake.brontoplayer.playback

import android.app.PendingIntent
import android.content.Intent
import android.os.Bundle
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.util.UnstableApi
import androidx.media3.common.util.Util
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.session.CommandButton
import androidx.media3.session.DefaultMediaNotificationProvider
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import androidx.media3.session.SessionCommand
import androidx.media3.session.SessionError
import androidx.media3.session.SessionResult
import com.aemake.brontoplayer.MainActivity
import com.aemake.brontoplayer.R
import com.aemake.brontoplayer.data.prefs.AppSettings
import com.aemake.brontoplayer.di.ServiceLocator
import com.google.common.collect.ImmutableList
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking

/**
 * Background-capable audio service built on Media3. While playing it is promoted to a
 * foreground service of type `mediaPlayback` (declared in the manifest), so the OS keeps
 * audiobooks running with the screen off and the app in the background.
 *
 * Wires ExoPlayer to the audiobook behavior in [BookPlaybackTracker], [SleepTimer] and
 * [ChapterSkippingPlayer], and exposes it all through a [MediaSession].
 */
@OptIn(UnstableApi::class)
class PlaybackService : MediaSessionService() {

    private lateinit var player: ExoPlayer
    private lateinit var recorder: ProgressRecorder
    private lateinit var tracker: BookPlaybackTracker
    private lateinit var sleepTimer: SleepTimer
    private var session: MediaSession? = null

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val settings get() = ServiceLocator.settingsRepository

    /** Rewind / fast-forward buttons shown in the notification & on the lock screen. */
    private var mediaButtons: ImmutableList<CommandButton> = ImmutableList.of()

    override fun onCreate() {
        super.onCreate()
        setMediaNotificationProvider(
            DefaultMediaNotificationProvider.Builder(this)
                .setChannelName(R.string.notification_channel_name)
                .build(),
        )

        val initial = runBlocking { settings.settings.first() }
        val library = ServiceLocator.libraryRepository
        player = createPlayer()
        recorder = ProgressRecorder(library)
        tracker = BookPlaybackTracker(player, library, recorder, scope)
        sleepTimer = SleepTimer(
            player = player,
            scope = scope,
            chapters = { tracker.chapters },
            onSleep = tracker::pauseForSleep,
            onStateChanged = ::publishSleep,
        )
        player.addListener(tracker)
        player.addListener(sleepTimer)
        applySettings(initial)

        mediaButtons = createMediaButtons()
        session = createSession()

        scope.launch { settings.settings.collect(::applySettings) }
        scope.launch { saveProgressPeriodically() }
    }

    private fun createPlayer(): ExoPlayer = ExoPlayer.Builder(this)
        .setMediaSourceFactory(DefaultMediaSourceFactory(DocumentDataSource.Factory(this)))
        .setAudioAttributes(
            AudioAttributes.Builder()
                .setUsage(C.USAGE_MEDIA)
                .setContentType(C.AUDIO_CONTENT_TYPE_SPEECH)
                .build(),
            /* handleAudioFocus = */ true,
        )
        .setHandleAudioBecomingNoisy(true)
        .setWakeMode(C.WAKE_MODE_LOCAL)
        .build()

    /**
     * Audiobook-appropriate notification / lock-screen controls: rewind, play/pause, forward. These
     * take the slots that skip-to-previous/next would otherwise occupy.
     */
    private fun createMediaButtons(): ImmutableList<CommandButton> = ImmutableList.of(
        CommandButton.Builder(CommandButton.ICON_REWIND)
            .setDisplayName(getString(R.string.rewind))
            .setSessionCommand(SessionCommand(PlaybackCommands.REWIND, Bundle.EMPTY))
            .setSlots(CommandButton.SLOT_BACK)
            .build(),
        CommandButton.Builder(CommandButton.ICON_FAST_FORWARD)
            .setDisplayName(getString(R.string.fast_forward))
            .setSessionCommand(SessionCommand(PlaybackCommands.FAST_FORWARD, Bundle.EMPTY))
            .setSlots(CommandButton.SLOT_FORWARD)
            .build(),
    )

    private fun createSession(): MediaSession {
        val sessionActivity = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        return MediaSession.Builder(this, ChapterSkippingPlayer(player) { tracker.chapters })
            .setId("BrontoPlayerSession")
            .setCallback(SessionCallback())
            .setSessionActivity(sessionActivity)
            .setMediaButtonPreferences(mediaButtons)
            .build()
    }

    private fun applySettings(settings: AppSettings) {
        player.skipSilenceEnabled = settings.skipSilence
        tracker.autoRewindMs = settings.autoRewindSeconds * 1000L
        player.setSeekBackIncrementMs(settings.rewindSeconds * 1000L)
        player.setSeekForwardIncrementMs(settings.forwardSeconds * 1000L)
    }

    /**
     * Only saves while actually playing: the position is unchanged while paused (and was already
     * saved on pause), so skipping those ticks avoids redundant fsync churn without widening the
     * power-loss window. A short interval keeps at most a few seconds of listening at risk if the
     * battery dies mid-playback.
     */
    private suspend fun saveProgressPeriodically() {
        while (scope.isActive) {
            delay(PROGRESS_SAVE_INTERVAL_MS)
            if (player.isPlaying) tracker.saveProgress()
        }
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession? = session

    override fun onTaskRemoved(rootIntent: Intent?) {
        // Also covers a failed player, which is idle but still set to play.
        if (player.mediaItemCount == 0 || Util.shouldShowPlayButton(player, /* shouldShowPlayIfSuppressed= */ false)) {
            stopSelf()
        }
    }

    override fun onDestroy() {
        tracker.saveProgress()
        scope.cancel()
        player.removeListener(tracker)
        player.removeListener(sleepTimer)
        session?.release()
        session = null
        player.release()
        recorder.close()
        super.onDestroy()
    }

    // ---------------------------------------------------------------------------------------------
    // Session callback: connection, custom commands, URI resolution
    // ---------------------------------------------------------------------------------------------

    private inner class SessionCallback : MediaSession.Callback {

        override fun onConnect(
            session: MediaSession,
            controller: MediaSession.ControllerInfo,
        ): MediaSession.ConnectionResult {
            val sessionCommands = MediaSession.ConnectionResult.DEFAULT_SESSION_COMMANDS.buildUpon()
                .add(SessionCommand(PlaybackCommands.SET_SLEEP_TIMER, Bundle.EMPTY))
                .add(SessionCommand(PlaybackCommands.CANCEL_SLEEP_TIMER, Bundle.EMPTY))
                .add(SessionCommand(PlaybackCommands.REWIND, Bundle.EMPTY))
                .add(SessionCommand(PlaybackCommands.FAST_FORWARD, Bundle.EMPTY))
                .build()
            return MediaSession.ConnectionResult.AcceptedResultBuilder(session)
                .setAvailableSessionCommands(sessionCommands)
                .setMediaButtonPreferences(mediaButtons)
                .build()
        }

        override fun onCustomCommand(
            session: MediaSession,
            controller: MediaSession.ControllerInfo,
            customCommand: SessionCommand,
            args: Bundle,
        ): ListenableFuture<SessionResult> {
            when (customCommand.customAction) {
                PlaybackCommands.SET_SLEEP_TIMER -> {
                    val durationMs = args.getLong(PlaybackCommands.ARG_SLEEP_DURATION_MS, 0L)
                    val endOfChapter = args.getBoolean(PlaybackCommands.ARG_SLEEP_END_OF_CHAPTER, false)
                    if (endOfChapter) sleepTimer.startEndOfChapter() else sleepTimer.startCountdown(durationMs)
                    return success()
                }
                PlaybackCommands.CANCEL_SLEEP_TIMER -> {
                    sleepTimer.cancel()
                    return success()
                }
                PlaybackCommands.REWIND -> {
                    player.seekBack()
                    return success()
                }
                PlaybackCommands.FAST_FORWARD -> {
                    player.seekForward()
                    return success()
                }
            }
            return Futures.immediateFuture(SessionResult(SessionError.ERROR_NOT_SUPPORTED))
        }

        override fun onAddMediaItems(
            mediaSession: MediaSession,
            controller: MediaSession.ControllerInfo,
            mediaItems: MutableList<MediaItem>,
        ): ListenableFuture<MutableList<MediaItem>> {
            // MediaController strips the URI (localConfiguration) when crossing the binder,
            // so rebuild each item's URI from its mediaId (which we set to the content URI).
            val resolved = mediaItems.map { item ->
                if (item.localConfiguration != null) item
                else item.buildUpon().setUri(item.mediaId).build()
            }.toMutableList()
            return Futures.immediateFuture(resolved)
        }
    }

    private fun success(): ListenableFuture<SessionResult> =
        Futures.immediateFuture(SessionResult(SessionResult.RESULT_SUCCESS))

    // ---------------------------------------------------------------------------------------------
    // Session extras broadcasts
    // ---------------------------------------------------------------------------------------------

    private fun publishSleep(state: SleepState) {
        val extras = Bundle().apply {
            putBoolean(PlaybackCommands.EXTRA_SLEEP_ACTIVE, state.active)
            putLong(PlaybackCommands.EXTRA_SLEEP_REMAINING_MS, state.remainingMs)
            putBoolean(PlaybackCommands.EXTRA_SLEEP_END_OF_CHAPTER, state.endOfChapter)
        }
        session?.setSessionExtras(extras)
    }

    private companion object {
        // How often the position is flushed to disk during active playback. Bounds the worst-case
        // amount of listening lost to a hard power-off; kept short since each write is a cheap,
        // durable (synchronous=FULL) single-row update.
        const val PROGRESS_SAVE_INTERVAL_MS = 5_000L
    }
}
