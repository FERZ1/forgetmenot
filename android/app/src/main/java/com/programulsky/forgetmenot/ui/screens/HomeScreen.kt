package com.programulsky.forgetmenot.ui.screens

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.programulsky.forgetmenot.R
import com.programulsky.forgetmenot.domain.AllState
import com.programulsky.forgetmenot.domain.Item
import com.programulsky.forgetmenot.domain.Lists
import com.programulsky.forgetmenot.domain.TodayState
import com.programulsky.forgetmenot.sync.SyncStatus
import com.programulsky.forgetmenot.ui.Format
import com.programulsky.forgetmenot.ui.MainViewModel
import com.programulsky.forgetmenot.ui.Navigator
import com.programulsky.forgetmenot.ui.Permissions
import com.programulsky.forgetmenot.ui.components.ConflictsBanner
import com.programulsky.forgetmenot.ui.components.MainNavBar
import com.programulsky.forgetmenot.ui.components.RowActions
import com.programulsky.forgetmenot.ui.components.SectionHeader
import com.programulsky.forgetmenot.ui.components.Segmented
import com.programulsky.forgetmenot.ui.components.SyncIndicator
import com.programulsky.forgetmenot.ui.components.Tab
import com.programulsky.forgetmenot.ui.components.TaskRow
import com.programulsky.forgetmenot.ui.components.UpdateBanner
import com.programulsky.forgetmenot.ui.components.WarningBanner
import com.programulsky.forgetmenot.ui.components.showUndo
import com.programulsky.forgetmenot.ui.components.withMenu
import com.programulsky.forgetmenot.ui.rememberResumeTick
import com.programulsky.forgetmenot.ui.theme.LocalPalette
import java.time.Instant
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HomeScreen(vm: MainViewModel, nav: Navigator) {
    val items by vm.items.collectAsStateWithLifecycle()
    val now by vm.now.collectAsStateWithLifecycle()
    val syncStatus by vm.syncStatus.collectAsStateWithLifecycle()
    val unsent by vm.unsent.collectAsStateWithLifecycle()
    val conflicts by vm.conflicts.collectAsStateWithLifecycle()
    val storageProblem by vm.storageProblem.collectAsStateWithLifecycle()
    val update by vm.update.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val p = LocalPalette.current
    val snackbar = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    var tab by rememberSaveable { mutableIntStateOf(0) }

    val resumeTick = rememberResumeTick()
    LaunchedEffect(resumeTick) { vm.updateResumed() }
    val hasDeadlines = items?.any { it.isOpen && it.deadlineAt != null } == true
    val warn = remember(resumeTick, hasDeadlines) { hasDeadlines && Permissions.anyCriticalMissing(context) }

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
                    Column {
                        Text(stringResource(R.string.app_name), style = MaterialTheme.typography.titleLarge)
                        Text(
                            Format.weekdayDate(context, Lists.localDate(now)),
                            style = MaterialTheme.typography.bodySmall,
                            color = p.ink2,
                        )
                    }
                },
                actions = {
                    SyncIndicator(syncStatus, unsent, onClick = {
                        when (syncStatus) {
                            SyncStatus.NeedsLogin, is SyncStatus.Failed -> nav.account()
                            else -> vm.syncNow()
                        }
                    })
                },
            )
        },
        // Поиск, категории, заметки, корзина и настройки — в нижнем меню.
        bottomBar = { MainNavBar(Tab.TODAY, nav) },
        floatingActionButton = {
            FloatingActionButton(onClick = { nav.create() }) {
                Icon(Icons.Filled.Add, contentDescription = stringResource(R.string.create))
            }
        },
        snackbarHost = { SnackbarHost(snackbar) },
    ) { padding ->
        Column(Modifier.padding(padding).fillMaxSize()) {
            if (warn) {
                WarningBanner(stringResource(R.string.banner_permissions), onClick = { nav.settings(SettingsPage.NOTIFY) })
            }
            UpdateBanner(
                update,
                onInstall = { vm.installUpdate() },
                onPermission = { runCatching { context.startActivity(vm.updatePermissionIntent()) } },
            )
            ConflictsBanner(conflicts.size) { conflicts.firstOrNull()?.let { nav.open(it.id) } }
            when (storageProblem) {
                "quota" -> WarningBanner(stringResource(R.string.storage_quota), onClick = {})
                "disk" -> WarningBanner(stringResource(R.string.storage_disk), onClick = {})
                else -> Unit
            }
            Segmented(
                options = listOf(
                    stringResource(R.string.tab_today),
                    stringResource(R.string.tab_week),
                    stringResource(R.string.tab_all),
                ),
                selected = tab,
                onSelect = { tab = it },
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp).fillMaxWidth(),
            )
            val list = items
            if (list == null) {
                Box(Modifier.fillMaxSize())
            } else {
                when (tab) {
                    // Закреплённые (0.10.0) — наверху «Сегодня» и «Все»; «7 дней» — по дням, как календарь.
                    0 -> TodayList(
                        state = Lists.today(Lists.unpinned(list), now),
                        pinned = Lists.pinned(list),
                        emptyDay = Lists.today(list, now).isEmptyDay,
                        now = now,
                        actions = actions,
                        onAllNotes = { nav.notes() },
                    )
                    1 -> DaysList(Lists.byDays(list, now, days = Lists.WEEK_DAYS), emptyList(), now, actions, showNotes = false)
                    else -> DaysList(Lists.byDays(Lists.unpinned(list), now), Lists.pinned(list), now, actions, showNotes = true)
                }
            }
        }
    }
}

private val LIST_PADDING = PaddingValues(bottom = 96.dp)

@Composable
private fun TodayList(
    state: TodayState,
    pinned: List<Item>,
    emptyDay: Boolean,
    now: Instant,
    actions: RowActions,
    onAllNotes: () -> Unit,
) {
    val context = LocalContext.current
    val p = LocalPalette.current
    LazyColumn(Modifier.fillMaxSize(), contentPadding = LIST_PADDING) {
        section("h-pinned", context.getString(R.string.section_pinned), pinned, now, actions)
        section("h-overdue", context.getString(R.string.section_overdue), state.overdue, now, actions)
        section("h-today", context.getString(R.string.section_today), state.today, now, actions)
        if (emptyDay) {
            item(key = "empty") {
                Column(Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 28.dp)) {
                    Text(stringResource(R.string.empty_day_title), style = MaterialTheme.typography.headlineSmall, color = p.ink)
                    Spacer(Modifier.height(6.dp))
                    Text(stringResource(R.string.empty_day_subtitle), style = MaterialTheme.typography.bodyLarge, color = p.ink2)
                }
            }
            section("h-upcoming", context.getString(R.string.section_upcoming), state.upcoming, now, actions, showCount = false)
        }
        if (state.notesTotal > 0) {
            item(key = "h-notes") { SectionHeader(stringResource(R.string.section_notes), state.notesTotal) }
            items(state.latestNotes, key = { it.id }) { item -> TaskRow(item, now, actions) }
            val more = state.notesTotal - state.latestNotes.size
            if (more > 0) {
                item(key = "more-notes") {
                    Text(
                        context.resources.getQuantityString(R.plurals.more_notes, more, more) + "  →",
                        style = MaterialTheme.typography.bodyLarge,
                        color = p.accent,
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable(onClick = onAllNotes)
                            .padding(horizontal = 20.dp, vertical = 14.dp),
                    )
                }
            }
        }
    }
}

@Composable
private fun DaysList(state: AllState, pinned: List<Item>, now: Instant, actions: RowActions, showNotes: Boolean) {
    val context = LocalContext.current
    val p = LocalPalette.current
    val today = Lists.localDate(now)
    LazyColumn(Modifier.fillMaxSize(), contentPadding = LIST_PADDING) {
        section("h-pinned", context.getString(R.string.section_pinned), pinned, now, actions)
        section("h-overdue", context.getString(R.string.section_overdue), state.overdue, now, actions)
        for (day in state.days) {
            section("h-${day.date}", Format.dayTitle(context, day.date, today), day.items, now, actions)
        }
        if (showNotes) {
            section("h-notes", context.getString(R.string.section_notes), state.notes, now, actions)
        }
        if (pinned.isEmpty() && state.overdue.isEmpty() && state.days.isEmpty() && (!showNotes || state.notes.isEmpty())) {
            item(key = "empty") {
                Text(
                    stringResource(R.string.empty_list),
                    style = MaterialTheme.typography.bodyLarge,
                    color = p.ink2,
                    modifier = Modifier.padding(24.dp),
                )
            }
        }
    }
}

private fun LazyListScope.section(
    key: String,
    title: String,
    list: List<Item>,
    now: Instant,
    actions: RowActions,
    showCount: Boolean = true,
) {
    if (list.isEmpty()) return
    item(key = key) { SectionHeader(title, if (showCount) list.size else null) }
    items(list, key = { it.id }) { item -> TaskRow(item, now, actions) }
}
