package com.aemake.brontoplayer.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.only
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Modifier
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.aemake.brontoplayer.data.db.BookEntity
import com.aemake.brontoplayer.di.ServiceLocator
import com.aemake.brontoplayer.ui.about.AboutScreen
import com.aemake.brontoplayer.ui.bookmarks.BookmarksScreen
import com.aemake.brontoplayer.ui.library.LibraryScreen
import com.aemake.brontoplayer.ui.player.MiniPlayer
import com.aemake.brontoplayer.ui.player.PlayerScreen
import com.aemake.brontoplayer.ui.player.miniPlayerInsets
import com.aemake.brontoplayer.ui.settings.SettingsScreen

@Composable
fun BrontoApp() {
    val backStack = rememberSaveable(saver = BackStack.Saver) { BackStack() }
    val screenStates = rememberSaveableStateHolder()
    fun leave(keys: List<String>) = keys.forEach(screenStates::removeState)

    val connection = ServiceLocator.playbackConnection
    val playback by connection.state.collectAsStateWithLifecycle()

    val activeBook by produceState<BookEntity?>(initialValue = null, playback.bookId) {
        val id = playback.bookId
        value = null
        if (id != null) {
            ServiceLocator.libraryRepository.observeBook(id).collect { value = it }
        }
    }
    val miniPlayerBook = activeBook?.takeIf { backStack.current !is Route.Player }

    BackHandler(enabled = backStack.canPop) { leave(backStack.pop()) }

    Column(Modifier.fillMaxSize()) {
        // The mini player sits below the screen and covers the navigation bar area itself.
        val insetsBelow = if (miniPlayerBook != null) {
            miniPlayerInsets().only(WindowInsetsSides.Bottom)
        } else {
            WindowInsets(0, 0, 0, 0)
        }
        Box(Modifier.weight(1f).consumeWindowInsets(insetsBelow)) {
            screenStates.SaveableStateProvider(backStack.currentKey) {
                Screen(
                    route = backStack.current,
                    onOpenBook = { leave(backStack.openPlayer(it)) },
                    onPush = backStack::push,
                    onBack = { leave(backStack.pop()) },
                )
            }
        }
        if (miniPlayerBook != null) {
            MiniPlayer(
                book = miniPlayerBook,
                showPause = playback.showPause,
                isBuffering = playback.isBuffering,
                positionMs = playback.positionMs,
                durationMs = miniPlayerBook.durationMs.takeIf { it > 0 } ?: playback.durationMs,
                onClick = { leave(backStack.openPlayer(miniPlayerBook.id)) },
                onPlayPause = connection::togglePlayPause,
            )
        }
    }
}

@Composable
private fun Screen(
    route: Route,
    onOpenBook: (String) -> Unit,
    onPush: (Route) -> Unit,
    onBack: () -> Unit,
) {
    when (route) {
        Route.Library -> LibraryScreen(
            onOpenBook = { onOpenBook(it.id) },
            onOpenSettings = { onPush(Route.Settings) },
        )
        is Route.Player -> PlayerScreen(
            bookId = route.bookId,
            onBack = onBack,
            onOpenBookmarks = { onPush(Route.Bookmarks(route.bookId)) },
        )
        is Route.Bookmarks -> BookmarksScreen(bookId = route.bookId, onBack = onBack)
        Route.Settings -> SettingsScreen(onBack = onBack, onOpenAbout = { onPush(Route.About) })
        Route.About -> AboutScreen(onBack = onBack)
    }
}
