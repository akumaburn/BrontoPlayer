package com.aemake.brontoplayer.ui.library

import android.content.res.Resources
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.basicMarquee
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.LibraryBooks
import androidx.compose.material.icons.automirrored.outlined.Sort
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.outlined.CreateNewFolder
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.aemake.brontoplayer.R
import com.aemake.brontoplayer.data.db.BookEntity
import com.aemake.brontoplayer.data.prefs.SortOrder
import com.aemake.brontoplayer.data.repository.ImportFailure
import com.aemake.brontoplayer.data.repository.ImportResult
import com.aemake.brontoplayer.ui.components.CoverImage

private val IMPORT_MIME_TYPES = arrayOf(
    "audio/mp4", "audio/m4b", "audio/x-m4b", "audio/*", "video/mp4", "application/octet-stream",
)

@OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)
@Composable
fun LibraryScreen(
    onOpenBook: (BookEntity) -> Unit,
    onOpenSettings: () -> Unit,
    viewModel: LibraryViewModel = viewModel(factory = LibraryViewModel.factory()),
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }

    val openDocuments = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenMultipleDocuments(),
    ) { uris -> viewModel.importDocuments(uris) }
    val openFolder = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocumentTree(),
    ) { uri -> uri?.let(viewModel::importFolder) }

    val shownFailures by viewModel.shownFailures.collectAsStateWithLifecycle()
    var bookToRemoveId by rememberSaveable { mutableStateOf<String?>(null) }
    val resources = LocalResources.current

    LaunchedEffect(state.message) {
        val message = state.message ?: return@LaunchedEffect
        val importFailures = (message as? LibraryMessage.Imported)?.result?.failures.orEmpty()
        try {
            val result = snackbarHostState.showSnackbar(
                message = message.describe(resources),
                actionLabel = if (importFailures.isEmpty()) null else resources.getString(R.string.import_details),
                duration = SnackbarDuration.Long,
            )
            if (result == SnackbarResult.ActionPerformed) viewModel.showFailures(importFailures)
        } finally {
            // Also when leaving the screen, so the message doesn't come back on return.
            viewModel.consumeMessage(message)
        }
    }

    var sortMenuOpen by remember { mutableStateOf(false) }
    var addMenuOpen by remember { mutableStateOf(false) }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.library_title)) },
                actions = {
                    Box {
                        IconButton(onClick = { sortMenuOpen = true }) {
                            Icon(Icons.AutoMirrored.Outlined.Sort, contentDescription = stringResource(R.string.sort))
                        }
                        SortMenu(
                            expanded = sortMenuOpen,
                            current = state.sortOrder,
                            onDismiss = { sortMenuOpen = false },
                            onSelect = { viewModel.setSortOrder(it); sortMenuOpen = false },
                        )
                    }
                    IconButton(onClick = onOpenSettings) {
                        Icon(Icons.Filled.Settings, contentDescription = stringResource(R.string.settings))
                    }
                },
            )
        },
        floatingActionButton = {
            Box {
                FloatingActionButton(onClick = { addMenuOpen = true }) {
                    Icon(Icons.Filled.Add, contentDescription = stringResource(R.string.add_books))
                }
                DropdownMenu(expanded = addMenuOpen, onDismissRequest = { addMenuOpen = false }) {
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.add_books)) },
                        leadingIcon = { Icon(Icons.AutoMirrored.Outlined.LibraryBooks, contentDescription = null) },
                        onClick = {
                            addMenuOpen = false
                            openDocuments.launch(IMPORT_MIME_TYPES)
                        },
                    )
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.add_folder)) },
                        leadingIcon = { Icon(Icons.Outlined.CreateNewFolder, contentDescription = null) },
                        onClick = {
                            addMenuOpen = false
                            openFolder.launch(null)
                        },
                    )
                }
            }
        },
        snackbarHost = { SnackbarHost(snackbarHostState) },
    ) { padding ->
        Box(Modifier.fillMaxSize().padding(padding)) {
            if (state.isImporting) {
                LinearProgressIndicator(Modifier.fillMaxWidth())
            }
            if (state.books.isEmpty() && !state.isLoading && !state.isImporting) {
                EmptyLibrary(Modifier.fillMaxSize())
            } else {
                LazyVerticalGrid(
                    columns = GridCells.Adaptive(minSize = 160.dp),
                    // Extra room at the bottom lets the last row scroll clear of the add button.
                    contentPadding = PaddingValues(start = 12.dp, end = 12.dp, top = 12.dp, bottom = 88.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    items(state.books, key = { it.id }) { book ->
                        BookCard(
                            book = book,
                            isActive = book.id == state.activeBookId,
                            onOpen = { onOpenBook(book) },
                            onRemove = { bookToRemoveId = book.id },
                            onToggleFinished = { viewModel.toggleFinished(book) },
                        )
                    }
                }
            }
        }
    }

    state.books.find { it.id == bookToRemoveId }?.let { book ->
        RemoveBookDialog(
            book = book,
            onConfirm = { viewModel.removeBook(book); bookToRemoveId = null },
            onDismiss = { bookToRemoveId = null },
        )
    }
    if (shownFailures.isNotEmpty()) {
        ImportFailuresDialog(shownFailures, onDismiss = viewModel::dismissFailures)
    }
}

@Composable
private fun RemoveBookDialog(book: BookEntity, onConfirm: () -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.remove_confirm_title, book.title)) },
        text = { Text(stringResource(R.string.remove_confirm_message)) },
        confirmButton = { TextButton(onClick = onConfirm) { Text(stringResource(R.string.remove)) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}

@Composable
private fun ImportFailuresDialog(failures: List<ImportFailure>, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.import_failures_title)) },
        text = {
            LazyColumn(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                items(failures) { failure ->
                    Column {
                        Text(failure.fileName, fontWeight = FontWeight.SemiBold)
                        Text(failure.reason, style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.close)) } },
    )
}

private fun LibraryMessage.describe(resources: Resources): String = when (this) {
    is LibraryMessage.Imported -> result.describe(resources)
    LibraryMessage.RemoveFailed -> resources.getString(R.string.remove_failed)
}

private fun ImportResult.describe(resources: Resources): String {
    val succeeded = imported + restored + skipped
    if (succeeded == 0 && failures.size == 1) {
        return resources.getString(R.string.import_failed, failures.single().fileName)
    }
    val parts = listOf(
        R.plurals.import_added to imported,
        R.plurals.import_restored to restored,
        R.plurals.import_skipped to skipped,
        R.plurals.import_failures to failures.size,
    ).filter { (_, count) -> count > 0 }
    if (parts.isEmpty()) return resources.getString(R.string.import_nothing_found)
    return parts.joinToString(", ") { (plural, count) -> resources.getQuantityString(plural, count, count) }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun BookCard(
    book: BookEntity,
    isActive: Boolean,
    onOpen: () -> Unit,
    onRemove: () -> Unit,
    onToggleFinished: () -> Unit,
) {
    var menuOpen by remember { mutableStateOf(false) }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .combinedClickable(onClick = onOpen, onLongClick = { menuOpen = true }),
    ) {
        Box {
            CoverImage(
                coverPath = book.coverPath,
                title = book.title,
                modifier = Modifier
                    .fillMaxWidth()
                    .aspectRatio(1f)
                    .shadow(8.dp, RoundedCornerShape(18.dp))
                    .clip(RoundedCornerShape(18.dp)),
            )
            if (isActive) {
                Surface(
                    color = MaterialTheme.colorScheme.primary,
                    shape = RoundedCornerShape(bottomEnd = 12.dp, topStart = 16.dp),
                    modifier = Modifier.align(Alignment.TopStart),
                ) {
                    Icon(
                        Icons.Filled.PlayArrow,
                        contentDescription = stringResource(R.string.now_playing),
                        tint = MaterialTheme.colorScheme.onPrimary,
                        modifier = Modifier.padding(4.dp),
                    )
                }
            }
            if (book.finished) {
                Surface(
                    color = MaterialTheme.colorScheme.tertiary,
                    shape = RoundedCornerShape(bottomStart = 12.dp, topEnd = 16.dp),
                    modifier = Modifier.align(Alignment.TopEnd),
                ) {
                    Icon(
                        Icons.Filled.Check,
                        contentDescription = stringResource(R.string.finished),
                        tint = MaterialTheme.colorScheme.onTertiary,
                        modifier = Modifier.padding(4.dp),
                    )
                }
            }
            DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                DropdownMenuItem(
                    text = {
                        Text(
                            stringResource(
                                if (book.finished) R.string.mark_unfinished else R.string.mark_finished,
                            ),
                        )
                    },
                    onClick = { menuOpen = false; onToggleFinished() },
                )
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.remove_from_library)) },
                    onClick = { menuOpen = false; onRemove() },
                )
            }
        }
        Spacer(Modifier.height(6.dp))
        // Single-line marquee title keeps every card the same height (so progress bars line up),
        // and long titles scroll instead of wrapping.
        Text(
            text = book.title,
            style = MaterialTheme.typography.titleSmall,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            modifier = Modifier.fillMaxWidth().basicMarquee(),
        )
        // Author and narrator line is always present (blank when unknown) to keep card heights uniform.
        Text(
            text = listOfNotNull(book.author, book.narrator).distinct().joinToString(" · "),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.fillMaxWidth().basicMarquee(),
        )
        Spacer(Modifier.height(6.dp))
        // Progress bar is always shown (empty when unstarted) so all cards align.
        LinearProgressIndicator(
            progress = { book.progress },
            modifier = Modifier
                .fillMaxWidth()
                .height(6.dp)
                .clip(RoundedCornerShape(50)),
        )
    }
}

@Composable
private fun SortMenu(
    expanded: Boolean,
    current: SortOrder,
    onDismiss: () -> Unit,
    onSelect: (SortOrder) -> Unit,
) {
    val labels = mapOf(
        SortOrder.RECENT to R.string.sort_recent,
        SortOrder.ADDED to R.string.sort_added,
        SortOrder.TITLE to R.string.sort_title,
        SortOrder.AUTHOR to R.string.sort_author,
        SortOrder.PROGRESS to R.string.sort_progress,
    )
    DropdownMenu(expanded = expanded, onDismissRequest = onDismiss) {
        labels.forEach { (order, label) ->
            DropdownMenuItem(
                text = { Text(stringResource(label)) },
                leadingIcon = { RadioButton(selected = order == current, onClick = null) },
                modifier = Modifier.semantics { selected = order == current },
                onClick = { onSelect(order) },
            )
        }
    }
}

@Composable
private fun EmptyLibrary(modifier: Modifier = Modifier) {
    Column(
        modifier = modifier.verticalScroll(rememberScrollState()).padding(32.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Surface(
            shape = CircleShape,
            color = MaterialTheme.colorScheme.primaryContainer,
            modifier = Modifier.size(116.dp),
        ) {
            Box(contentAlignment = Alignment.Center) {
                Icon(
                    Icons.AutoMirrored.Outlined.LibraryBooks,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onPrimaryContainer,
                    modifier = Modifier.size(54.dp),
                )
            }
        }
        Spacer(Modifier.height(22.dp))
        Text(
            stringResource(R.string.library_empty_title),
            style = MaterialTheme.typography.titleLarge,
            fontWeight = FontWeight.SemiBold,
        )
        Spacer(Modifier.height(8.dp))
        Text(
            stringResource(R.string.library_empty_subtitle),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
    }
}
