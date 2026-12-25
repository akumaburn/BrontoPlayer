package com.aemake.brontoplayer.ui.player

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.aemake.brontoplayer.data.db.BookEntity
import com.aemake.brontoplayer.data.db.ChapterEntity
import com.aemake.brontoplayer.data.prefs.AppSettings
import com.aemake.brontoplayer.data.prefs.SettingsRepository
import com.aemake.brontoplayer.data.repository.LibraryRepository
import com.aemake.brontoplayer.di.ServiceLocator
import com.aemake.brontoplayer.playback.ChapterNavigator
import com.aemake.brontoplayer.playback.PlaybackConnection
import com.aemake.brontoplayer.playback.PlayerUiState
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

data class PlayerScreenState(
    val book: BookEntity? = null,
    val chapters: List<ChapterEntity> = emptyList(),
    val playback: PlayerUiState = PlayerUiState(),
    val settings: AppSettings = AppSettings(),
    val isActive: Boolean = false,
    val positionMs: Long = 0L,
    val durationMs: Long = 0L,
    val currentChapterIndex: Int = 0,
    val speed: Float = 1f,
) {
    val currentChapter: ChapterEntity? get() = chapters.getOrNull(currentChapterIndex)
    val hasNextChapter: Boolean get() = currentChapterIndex < chapters.lastIndex
}

class PlayerViewModel(
    private val library: LibraryRepository,
    private val settingsRepo: SettingsRepository,
    private val connection: PlaybackConnection,
    private val bookId: String,
) : ViewModel() {

    val state: StateFlow<PlayerScreenState> = combine(
        library.observeBook(bookId),
        library.observeChapters(bookId),
        connection.state,
        settingsRepo.settings,
    ) { book, chapters, playback, settings ->
        val isActive = playback.bookId == bookId
        val position = if (isActive) playback.positionMs else (book?.resumePositionMs ?: 0L)
        val duration = book?.durationMs?.takeIf { it > 0 } ?: if (isActive) playback.durationMs else 0L
        val chapterIndex = ChapterNavigator.indexAt(chapters, position)
        PlayerScreenState(
            book = book,
            chapters = chapters,
            playback = playback,
            settings = settings,
            isActive = isActive,
            positionMs = position,
            durationMs = duration,
            currentChapterIndex = chapterIndex,
            speed = if (isActive) playback.speed else book?.speedOr(settings.defaultSpeed) ?: settings.defaultSpeed,
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), PlayerScreenState())

    fun playPause() {
        val s = state.value
        val b = s.book ?: return
        if (s.isActive) connection.togglePlayPause() else connection.playBook(b)
    }

    fun rewind() = moveBy(-state.value.settings.rewindSeconds * 1000L)

    fun fastForward() = moveBy(state.value.settings.forwardSeconds * 1000L)

    fun nextChapter() {
        val s = state.value
        ChapterNavigator.nextStart(s.chapters, s.positionMs)?.let(::seekTo)
    }

    fun previousChapter() {
        val s = state.value
        ChapterNavigator.previousStart(s.chapters, s.positionMs)?.let(::seekTo)
    }

    /**
     * Moves the player when this book is loaded. Otherwise only the book's resume point changes, so
     * browsing one book never disturbs another that is playing.
     */
    fun seekTo(positionMs: Long) {
        if (state.value.isActive) {
            connection.seekTo(bookId, positionMs)
        } else {
            viewModelScope.launch { library.moveResumePoint(bookId, positionMs) }
        }
    }

    private fun moveBy(deltaMs: Long) {
        if (state.value.isActive) {
            connection.seekBy(bookId, deltaMs)
        } else {
            viewModelScope.launch { library.shiftResumePoint(bookId, deltaMs) }
        }
    }

    /** Jumps to [chapter] and starts playing, loading the book if necessary. */
    fun jumpToChapter(chapter: ChapterEntity) {
        state.value.book?.let { connection.playBookAt(it, chapter.startMs) }
    }

    fun setSpeed(speed: Float) {
        connection.setSpeed(bookId, speed)
        viewModelScope.launch { library.setSpeed(bookId, speed) }
    }

    fun toggleSkipSilence() {
        val enabled = !state.value.settings.skipSilence
        viewModelScope.launch { settingsRepo.setSkipSilence(enabled) }
    }

    fun setSleepTimer(durationMs: Long, endOfChapter: Boolean) =
        connection.setSleepTimer(durationMs, endOfChapter)

    fun cancelSleepTimer() = connection.cancelSleepTimer()

    fun addBookmark(note: String?) {
        val s = state.value
        val b = s.book ?: return
        viewModelScope.launch {
            library.addBookmark(
                bookId = b.id,
                positionMs = s.positionMs,
                chapterIndex = s.currentChapterIndex,
                chapterTitle = s.currentChapter?.title ?: b.title,
                note = note,
            )
        }
    }

    companion object {
        fun factory(bookId: String) = viewModelFactory {
            initializer {
                PlayerViewModel(
                    ServiceLocator.libraryRepository,
                    ServiceLocator.settingsRepository,
                    ServiceLocator.playbackConnection,
                    bookId,
                )
            }
        }
    }
}
