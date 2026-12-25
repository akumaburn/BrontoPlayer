package com.aemake.brontoplayer.ui.library

import android.net.Uri
import android.util.Log
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.aemake.brontoplayer.data.db.BookEntity
import com.aemake.brontoplayer.data.prefs.SettingsRepository
import com.aemake.brontoplayer.data.prefs.SortOrder
import com.aemake.brontoplayer.data.repository.ImportFailure
import com.aemake.brontoplayer.data.repository.ImportResult
import com.aemake.brontoplayer.data.repository.LibraryRepository
import com.aemake.brontoplayer.di.ServiceLocator
import com.aemake.brontoplayer.playback.PlaybackConnection
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class LibraryUiState(
    val books: List<BookEntity> = emptyList(),
    val sortOrder: SortOrder = SortOrder.RECENT,
    /** True until the library has been read, to tell "still loading" from "empty". */
    val isLoading: Boolean = true,
    val isImporting: Boolean = false,
    val activeBookId: String? = null,
    val message: LibraryMessage? = null,
)

/** A one-off outcome to report to the user. */
sealed interface LibraryMessage {
    data class Imported(val result: ImportResult) : LibraryMessage
    data object RemoveFailed : LibraryMessage
}

class LibraryViewModel(
    private val library: LibraryRepository,
    private val settingsRepo: SettingsRepository,
    private val connection: PlaybackConnection,
) : ViewModel() {

    private val activeImports = MutableStateFlow(0)
    private val message = MutableStateFlow<LibraryMessage?>(null)
    private val _shownFailures = MutableStateFlow<List<ImportFailure>>(emptyList())

    /** Import failures whose details the user is looking at. */
    val shownFailures: StateFlow<List<ImportFailure>> = _shownFailures.asStateFlow()

    val state: StateFlow<LibraryUiState> = combine(
        library.observeBooks(),
        settingsRepo.settings,
        connection.state.map { it.bookId }.distinctUntilChanged(),
        activeImports,
        message,
    ) { books, settings, activeBookId, imports, msg ->
        LibraryUiState(
            books = sortBooks(books, settings.sortOrder),
            sortOrder = settings.sortOrder,
            isLoading = false,
            isImporting = imports > 0,
            activeBookId = activeBookId,
            message = msg,
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), LibraryUiState())

    private fun sortBooks(books: List<BookEntity>, order: SortOrder): List<BookEntity> = when (order) {
        SortOrder.RECENT -> books.sortedWith(compareByDescending<BookEntity> { it.lastPlayedAt }.thenByDescending { it.addedAt })
        SortOrder.ADDED -> books.sortedByDescending { it.addedAt }
        SortOrder.TITLE -> books.sortedBy { it.title.lowercase() }
        SortOrder.AUTHOR -> books.sortedBy { (it.author ?: "￿").lowercase() }
        SortOrder.PROGRESS -> books.sortedByDescending { it.progress }
    }

    fun importDocuments(uris: List<Uri>) {
        if (uris.isNotEmpty()) runImport { library.importDocuments(uris) }
    }

    fun importFolder(uri: Uri) = runImport { library.importFolder(uri) }

    private fun runImport(import: suspend () -> ImportResult) {
        viewModelScope.launch {
            activeImports.update { it + 1 }
            try {
                message.value = LibraryMessage.Imported(import())
            } finally {
                activeImports.update { it - 1 }
            }
        }
    }

    fun setSortOrder(order: SortOrder) {
        viewModelScope.launch { settingsRepo.setSortOrder(order) }
    }

    fun removeBook(book: BookEntity) {
        connection.unload(book.id)
        viewModelScope.launch {
            try {
                library.removeBook(book)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "Could not remove book", e)
                message.value = LibraryMessage.RemoveFailed
            }
        }
    }

    fun toggleFinished(book: BookEntity) {
        viewModelScope.launch { library.setFinished(book.id, !book.finished) }
    }

    /** Marks [shown] as reported, unless a newer message has replaced it. */
    fun consumeMessage(shown: LibraryMessage) {
        message.compareAndSet(shown, null)
    }

    fun showFailures(failures: List<ImportFailure>) {
        _shownFailures.value = failures
    }

    fun dismissFailures() {
        _shownFailures.value = emptyList()
    }

    companion object {
        private const val TAG = "LibraryViewModel"

        fun factory() = viewModelFactory {
            initializer {
                LibraryViewModel(
                    ServiceLocator.libraryRepository,
                    ServiceLocator.settingsRepository,
                    ServiceLocator.playbackConnection,
                )
            }
        }
    }
}
