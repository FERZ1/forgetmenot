package com.programulsky.forgetmenot.ui.screens

import android.content.Context
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.programulsky.forgetmenot.R
import com.programulsky.forgetmenot.domain.Item
import com.programulsky.forgetmenot.domain.Lists
import com.programulsky.forgetmenot.ui.Format
import com.programulsky.forgetmenot.ui.MainViewModel
import com.programulsky.forgetmenot.ui.Navigator
import com.programulsky.forgetmenot.ui.components.ItemRow
import com.programulsky.forgetmenot.ui.components.RowActions
import com.programulsky.forgetmenot.ui.components.TaskRow
import com.programulsky.forgetmenot.ui.components.showUndo
import com.programulsky.forgetmenot.ui.components.withMenu
import com.programulsky.forgetmenot.ui.theme.LocalPalette
import java.time.Instant
import kotlinx.coroutines.launch

/** Каркас простого списка: заголовок со стрелкой назад и содержимое. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ListScaffold(
    title: String,
    nav: Navigator,
    snackbar: SnackbarHostState? = null,
    actions: @Composable () -> Unit = {},
    fab: @Composable () -> Unit = {},
    content: @Composable (PaddingValues) -> Unit,
) {
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(title) },
                navigationIcon = {
                    IconButton(onClick = { nav.back() }) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(R.string.back))
                    }
                },
                actions = { actions() },
            )
        },
        snackbarHost = { if (snackbar != null) SnackbarHost(snackbar) },
        floatingActionButton = fab,
        content = content,
    )
}

@Composable
private fun EmptyText(text: String, padding: PaddingValues) {
    val p = LocalPalette.current
    Box(Modifier.padding(padding).fillMaxSize()) {
        Text(text, style = MaterialTheme.typography.bodyLarge, color = p.ink2, modifier = Modifier.padding(24.dp))
    }
}

/** Все заметки без срока — их полный список живёт здесь, а не на «Сегодня». */
@Composable
fun NotesScreen(vm: MainViewModel, nav: Navigator) {
    val items by vm.items.collectAsStateWithLifecycle()
    val now by vm.now.collectAsStateWithLifecycle()
    val snackbar = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    val undo = stringResource(R.string.undo)
    val doneMessage = stringResource(R.string.snack_done)
    val context = LocalContext.current
    val actions = RowActions(
        open = { nav.open(it.id) },
        done = { item ->
            vm.markDone(item.id)
            scope.launch { snackbar.showUndo(doneMessage, undo) { vm.undoDone(item) } }
        },
        postpone = {},
    ).withMenu(vm, nav, context, scope, snackbar)
    ListScaffold(
        stringResource(R.string.nav_notes),
        nav,
        snackbar,
        // Новая заметка — сразу без срока (0.10.0).
        fab = {
            FloatingActionButton(onClick = { nav.create(note = true) }) {
                Icon(Icons.Filled.Add, contentDescription = stringResource(R.string.note_new))
            }
        },
    ) { padding ->
        // Закреплённые заметки (0.10.0) — наверху.
        val notes = items?.let { all -> Lists.notes(all).sortedByDescending { it.pinned } }.orEmpty()
        if (items != null && notes.isEmpty()) {
            EmptyText(stringResource(R.string.empty_notes), padding)
        } else {
            LazyColumn(Modifier.padding(padding).fillMaxSize(), contentPadding = PaddingValues(bottom = 96.dp)) {
                items(notes, key = { it.id }) { item -> TaskRow(item, now, actions) }
            }
        }
    }
}

/** Выполненные и отменённые: хранятся вечно, вернуть в работу можно из карточки. */
@Composable
fun ArchiveScreen(vm: MainViewModel, nav: Navigator) {
    val items by vm.items.collectAsStateWithLifecycle()
    val now by vm.now.collectAsStateWithLifecycle()
    val context = LocalContext.current
    ListScaffold(stringResource(R.string.nav_archive), nav) { padding ->
        val archive = items?.let { Lists.archive(it) }.orEmpty()
        if (items != null && archive.isEmpty()) {
            EmptyText(stringResource(R.string.empty_archive), padding)
        } else {
            LazyColumn(Modifier.padding(padding).fillMaxSize(), contentPadding = PaddingValues(bottom = 32.dp)) {
                items(archive, key = { it.id }) { item ->
                    ArchivedRow(item, now, context.getString(R.string.closed_at, closedLabel(context, item, now))) {
                        nav.open(item.id)
                    }
                }
            }
        }
    }
}

private fun closedLabel(context: Context, item: Item, now: Instant): String =
    Format.deadline(context, item.completedAt ?: item.updatedAt, now)

@Composable
private fun ArchivedRow(item: Item, now: Instant, subtitle: String, onClick: () -> Unit) {
    val p = LocalPalette.current
    Column {
        ItemRow(item, now, onClick = onClick)
        Text(
            subtitle,
            style = MaterialTheme.typography.bodySmall,
            color = p.ink3,
            modifier = Modifier.padding(start = 20.dp, bottom = 8.dp),
        )
    }
}

/** Корзина: удалённое хранится 30 дней, потом исчезает само. */
@Composable
fun TrashScreen(vm: MainViewModel, nav: Navigator) {
    val items by vm.items.collectAsStateWithLifecycle()
    val now by vm.now.collectAsStateWithLifecycle()
    var confirmEmpty by remember { mutableStateOf(false) }
    val p = LocalPalette.current
    val trash = items?.let { Lists.trash(it) }.orEmpty()
    ListScaffold(
        stringResource(R.string.nav_trash),
        nav,
        actions = {
            if (trash.isNotEmpty()) {
                TextButton(onClick = { confirmEmpty = true }) { Text(stringResource(R.string.action_empty_trash)) }
            }
        },
    ) { padding ->
        if (items != null && trash.isEmpty()) {
            EmptyText(stringResource(R.string.empty_trash), padding)
        } else {
            LazyColumn(Modifier.padding(padding).fillMaxSize(), contentPadding = PaddingValues(bottom = 32.dp)) {
                items(trash, key = { it.id }) { item -> ItemRow(item, now, onClick = { nav.open(item.id) }) }
            }
        }
    }
    if (confirmEmpty) {
        AlertDialog(
            onDismissRequest = { confirmEmpty = false },
            title = { Text(stringResource(R.string.empty_trash_title)) },
            text = { Text(stringResource(R.string.delete_forever_text)) },
            confirmButton = {
                TextButton(onClick = {
                    confirmEmpty = false
                    vm.emptyTrash()
                }) { Text(stringResource(R.string.action_empty_trash), color = p.burning) }
            },
            dismissButton = {
                TextButton(onClick = { confirmEmpty = false }) { Text(stringResource(R.string.cancel)) }
            },
        )
    }
}
