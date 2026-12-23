package com.programulsky.forgetmenot.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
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
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.programulsky.forgetmenot.R
import com.programulsky.forgetmenot.data.CategoryProblem
import com.programulsky.forgetmenot.domain.Category
import com.programulsky.forgetmenot.domain.ContentRules
import com.programulsky.forgetmenot.domain.Item
import com.programulsky.forgetmenot.domain.Lists
import com.programulsky.forgetmenot.domain.Search
import com.programulsky.forgetmenot.ui.Format
import com.programulsky.forgetmenot.ui.MainViewModel
import com.programulsky.forgetmenot.ui.Navigator
import com.programulsky.forgetmenot.ui.components.ColorDialog
import com.programulsky.forgetmenot.ui.components.ItemRow
import com.programulsky.forgetmenot.ui.components.MainNavBar
import com.programulsky.forgetmenot.ui.components.ReorderableColumn
import com.programulsky.forgetmenot.ui.components.RowActions
import com.programulsky.forgetmenot.ui.components.SectionHeader
import com.programulsky.forgetmenot.ui.components.Tab
import com.programulsky.forgetmenot.ui.components.TaskRow
import com.programulsky.forgetmenot.ui.components.TextDialog
import com.programulsky.forgetmenot.ui.components.colorOf
import com.programulsky.forgetmenot.ui.components.showUndo
import com.programulsky.forgetmenot.ui.components.withMenu
import com.programulsky.forgetmenot.ui.theme.LocalPalette
import java.time.Instant
import kotlinx.coroutines.launch

// ------------------------------------------------------------------ поиск

/** Поиск по всем записям — на телефоне: сервер видит только шифротекст. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SearchScreen(vm: MainViewModel, nav: Navigator) {
    val items by vm.items.collectAsStateWithLifecycle()
    val categories by vm.categories.collectAsStateWithLifecycle()
    val now by vm.now.collectAsStateWithLifecycle()
    var query by rememberSaveable { mutableStateOf("") }
    val focus = remember { FocusRequester() }
    // Раздел открыли, чтобы искать: поле сразу ждёт ввода. Вернулись к найденному — клавиатура не мешает.
    LaunchedEffect(Unit) { if (query.isEmpty()) runCatching { focus.requestFocus() } }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    TextField(
                        value = query,
                        onValueChange = { query = it.take(200) },
                        placeholder = { Text(stringResource(R.string.search_placeholder)) },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                        colors = TextFieldDefaults.colors(
                            focusedContainerColor = Color.Transparent,
                            unfocusedContainerColor = Color.Transparent,
                            focusedIndicatorColor = Color.Transparent,
                            unfocusedIndicatorColor = Color.Transparent,
                        ),
                        modifier = Modifier.fillMaxWidth().focusRequester(focus),
                    )
                },
                actions = {
                    if (query.isNotEmpty()) {
                        IconButton(onClick = { query = "" }) {
                            Icon(Icons.Filled.Clear, contentDescription = stringResource(R.string.cancel))
                        }
                    }
                },
            )
        },
        bottomBar = { MainNavBar(Tab.SEARCH, nav) },
    ) { padding ->
        val found = remember(items, categories, query) { Search.search(items.orEmpty(), categories, query) }
        when {
            query.isBlank() -> Hint(stringResource(R.string.search_hint), padding)
            found.isEmpty() -> Hint(stringResource(R.string.search_empty), padding)
            else -> LazyColumn(Modifier.padding(padding).fillMaxSize(), contentPadding = PaddingValues(bottom = 32.dp)) {
                items(found, key = { it.id }) { item -> ItemRow(item, now, onClick = { nav.open(item.id) }) }
            }
        }
    }
}

@Composable
private fun Hint(text: String, padding: PaddingValues) {
    val p = LocalPalette.current
    Box(Modifier.padding(padding).fillMaxSize()) {
        Text(text, style = MaterialTheme.typography.bodyLarge, color = p.ink2, modifier = Modifier.padding(24.dp))
    }
}

// --------------------------------------------------------------- категории

/**
 * Категории: нажатие на имя — записи категории; точка — цвет; ⋮ — переименовать
 * и удалить; порядок — перетаскиванием за ручку.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CategoriesScreen(vm: MainViewModel, nav: Navigator) {
    val categories by vm.categories.collectAsStateWithLifecycle()
    val items by vm.items.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val p = LocalPalette.current
    val snackbar = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    val counts = remember(items) { Search.categoryCounts(items.orEmpty()) }
    var creating by remember { mutableStateOf(false) }
    var renaming by remember { mutableStateOf<Category?>(null) }
    var coloring by remember { mutableStateOf<Category?>(null) }
    var deleting by remember { mutableStateOf<Category?>(null) }

    val problem: (CategoryProblem) -> Unit = { why ->
        if (why == CategoryProblem.TAKEN) scope.launch { snackbar.showSnackbar(context.getString(R.string.category_taken)) }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.categories)) },
                navigationIcon = {
                    IconButton(onClick = { nav.back() }) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(R.string.back))
                    }
                },
            )
        },
        floatingActionButton = {
            FloatingActionButton(onClick = { creating = true }) {
                Icon(Icons.Filled.Add, contentDescription = stringResource(R.string.category_new))
            }
        },
        snackbarHost = { SnackbarHost(snackbar) },
    ) { padding ->
        Column(
            Modifier
                .padding(padding)
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 8.dp),
        ) {
            if (categories.isEmpty()) {
                Text(
                    stringResource(R.string.categories_empty),
                    style = MaterialTheme.typography.bodyLarge,
                    color = p.ink2,
                    modifier = Modifier.padding(8.dp),
                )
            } else {
                ReorderableColumn(
                    categories,
                    keyOf = { it.id },
                    enabled = true,
                    onMove = { category, index -> vm.moveCategory(category.id, index) },
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .background(p.surface),
                ) { category, handle ->
                    var menu by remember { mutableStateOf(false) }
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Box(handle.padding(start = 12.dp, top = 14.dp, bottom = 14.dp, end = 6.dp)) {
                            Icon(
                                Icons.Filled.Menu,
                                contentDescription = stringResource(R.string.checklist_reorder),
                                tint = p.ink3,
                                modifier = Modifier.size(18.dp),
                            )
                        }
                        Box(
                            Modifier
                                .size(26.dp)
                                .clip(CircleShape)
                                .background(colorOf(category.color))
                                .clickable { coloring = category },
                        )
                        Text(
                            category.name,
                            style = MaterialTheme.typography.bodyLarge,
                            color = p.ink,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier
                                .weight(1f)
                                .clickable { nav.category(category.id) }
                                .padding(horizontal = 14.dp, vertical = 14.dp),
                        )
                        counts[category.id]?.let {
                            Text(it.toString(), style = MaterialTheme.typography.bodyMedium, color = p.ink3)
                        }
                        Box {
                            IconButton(onClick = { menu = true }) {
                                Icon(Icons.Filled.MoreVert, contentDescription = stringResource(R.string.menu), tint = p.ink3)
                            }
                            DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                                DropdownMenuItem(
                                    text = { Text(stringResource(R.string.category_rename)) },
                                    onClick = {
                                        menu = false
                                        renaming = category
                                    },
                                )
                                DropdownMenuItem(
                                    text = { Text(stringResource(R.string.category_color)) },
                                    onClick = {
                                        menu = false
                                        coloring = category
                                    },
                                )
                                DropdownMenuItem(
                                    text = { Text(stringResource(R.string.category_delete), color = p.burning) },
                                    onClick = {
                                        menu = false
                                        deleting = category
                                    },
                                )
                            }
                        }
                    }
                }
            }
            Spacer(Modifier.height(96.dp))
        }
    }

    if (creating) {
        TextDialog(
            title = stringResource(R.string.category_new),
            initial = "",
            label = stringResource(R.string.category_name),
            confirm = stringResource(R.string.action_create),
            maxLength = ContentRules.MAX_CATEGORY_NAME,
            onDismiss = { creating = false },
            onConfirm = { name ->
                creating = false
                vm.createCategory(name) { _, why -> if (why != null) problem(why) }
            },
        )
    }
    renaming?.let { category ->
        TextDialog(
            title = stringResource(R.string.category_rename),
            initial = category.name,
            label = stringResource(R.string.category_name),
            confirm = stringResource(R.string.action_save),
            maxLength = ContentRules.MAX_CATEGORY_NAME,
            onDismiss = { renaming = null },
            onConfirm = { name ->
                renaming = null
                vm.updateCategory(category.copy(name = name), problem)
            },
        )
    }
    coloring?.let { category ->
        ColorDialog(
            current = category.color,
            onDismiss = { coloring = null },
            onPick = { color ->
                coloring = null
                vm.updateCategory(category.copy(color = color), problem)
            },
        )
    }
    deleting?.let { category ->
        AlertDialog(
            onDismissRequest = { deleting = null },
            title = { Text(stringResource(R.string.category_delete_title, category.name)) },
            text = { Text(stringResource(R.string.category_delete_text)) },
            confirmButton = {
                TextButton(onClick = {
                    deleting = null
                    vm.deleteCategory(category.id)
                }) { Text(stringResource(R.string.category_delete), color = p.burning) }
            },
            dismissButton = {
                TextButton(onClick = { deleting = null }) { Text(stringResource(R.string.cancel)) }
            },
        )
    }
}

/** Записи одной категории: просроченное, по дням, без срока, затем выполненные. «+» — новая запись сразу в ней. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CategoryScreen(vm: MainViewModel, id: String, nav: Navigator) {
    val items by vm.items.collectAsStateWithLifecycle()
    val categories by vm.categories.collectAsStateWithLifecycle()
    val now by vm.now.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val p = LocalPalette.current
    val snackbar = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    val category = categories.firstOrNull { it.id == id }

    val undo = stringResource(R.string.undo)
    val actions = RowActions(
        open = { nav.open(it.id) },
        done = { item ->
            val message = Format.doneMessage(context, item, Instant.now())
            vm.markDone(item.id)
            scope.launch { snackbar.showUndo(message, undo) { vm.undoDone(item) } }
        },
        postpone = { item ->
            val next = vm.postponeByDay(item)
            if (next != null) {
                val message = context.getString(R.string.snack_postponed, Format.deadline(context, next, Instant.now()))
                scope.launch { snackbar.showUndo(message, undo) { vm.put(item) } }
            }
        },
    ).withMenu(vm, nav, context, scope, snackbar)

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        if (category != null) {
                            Box(Modifier.size(12.dp).clip(CircleShape).background(colorOf(category.color)))
                            Spacer(Modifier.width(10.dp))
                        }
                        Text(category?.name.orEmpty(), maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                },
                navigationIcon = {
                    IconButton(onClick = { nav.back() }) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(R.string.back))
                    }
                },
            )
        },
        floatingActionButton = {
            if (category != null) {
                FloatingActionButton(onClick = { nav.create(categoryId = id) }) {
                    Icon(Icons.Filled.Add, contentDescription = stringResource(R.string.category_add_entry))
                }
            }
        },
        snackbarHost = { SnackbarHost(snackbar) },
    ) { padding ->
        val inCategory = remember(items, id) { items.orEmpty().filter { !it.inTrash && id in it.categoryIds } }
        if (items != null && inCategory.isEmpty()) {
            Hint(stringResource(R.string.category_empty), padding)
        } else {
            // Закреплённые (0.10.0) — наверху, в остальных разделах их нет.
            val state = Lists.byDays(Lists.unpinned(inCategory), now)
            val today = Lists.localDate(now)
            val closed = Lists.archive(inCategory)
            LazyColumn(Modifier.padding(padding).fillMaxSize(), contentPadding = PaddingValues(bottom = 96.dp)) {
                rows("h-pinned", context.getString(R.string.section_pinned), Lists.pinned(inCategory), now, actions)
                rows("h-overdue", context.getString(R.string.section_overdue), state.overdue, now, actions)
                for (day in state.days) {
                    rows("h-${day.date}", Format.dayTitle(context, day.date, today), day.items, now, actions)
                }
                rows("h-notes", context.getString(R.string.section_notes), state.notes, now, actions)
                if (closed.isNotEmpty()) {
                    item(key = "h-closed") { SectionHeader(context.getString(R.string.nav_archive), closed.size) }
                    items(closed, key = { it.id }) { item -> ItemRow(item, now, onClick = { nav.open(item.id) }) }
                }
            }
        }
    }
}

private fun LazyListScope.rows(key: String, title: String, list: List<Item>, now: Instant, actions: RowActions) {
    if (list.isEmpty()) return
    item(key = key) { SectionHeader(title, list.size) }
    items(list, key = { it.id }) { item -> TaskRow(item, now, actions) }
}
