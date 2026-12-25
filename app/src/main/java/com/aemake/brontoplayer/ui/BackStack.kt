package com.aemake.brontoplayer.ui

import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.listSaver

internal sealed interface Route {
    data object Library : Route
    data class Player(val bookId: String) : Route
    data class Bookmarks(val bookId: String) : Route
    data object Settings : Route
    data object About : Route
}

/**
 * The app's navigation history, always rooted at the library. Operations that drop entries return
 * their keys so state saved for those screens can be discarded.
 */
internal class BackStack(routes: List<Route> = listOf(Route.Library)) {

    private val entries = mutableStateListOf<Route>().apply { addAll(routes) }

    val current: Route get() = entries.last()
    val currentKey: String get() = keyAt(entries.lastIndex)
    val canPop: Boolean get() = entries.size > 1

    fun push(route: Route) {
        entries.add(route)
    }

    fun pop(): List<String> = if (canPop) dropAfter(entries.lastIndex - 1) else emptyList()

    /** Shows the player for [bookId], returning to it if it is already in the history. */
    fun openPlayer(bookId: String): List<String> {
        val route = Route.Player(bookId)
        val existing = entries.indexOf(route)
        if (existing >= 0) return dropAfter(existing)
        push(route)
        return emptyList()
    }

    private fun dropAfter(index: Int): List<String> {
        val dropped = (index + 1..entries.lastIndex).map(::keyAt)
        entries.removeRange(index + 1, entries.size)
        return dropped
    }

    private fun keyAt(index: Int): String = "$index:${encode(entries[index])}"

    companion object {
        private const val PLAYER = "player:"
        private const val BOOKMARKS = "bookmarks:"

        val Saver: Saver<BackStack, Any> = listSaver(
            save = { stack -> stack.entries.map(::encode) },
            restore = { saved -> BackStack(saved.map(::decode)) },
        )

        private fun encode(route: Route): String = when (route) {
            Route.Library -> "library"
            is Route.Player -> PLAYER + route.bookId
            is Route.Bookmarks -> BOOKMARKS + route.bookId
            Route.Settings -> "settings"
            Route.About -> "about"
        }

        private fun decode(value: String): Route = when {
            value.startsWith(PLAYER) -> Route.Player(value.removePrefix(PLAYER))
            value.startsWith(BOOKMARKS) -> Route.Bookmarks(value.removePrefix(BOOKMARKS))
            value == "settings" -> Route.Settings
            value == "about" -> Route.About
            else -> Route.Library
        }
    }
}
