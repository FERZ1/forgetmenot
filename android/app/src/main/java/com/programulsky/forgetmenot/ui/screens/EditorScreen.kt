package com.programulsky.forgetmenot.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.programulsky.forgetmenot.R
import com.programulsky.forgetmenot.data.CategoryProblem
import com.programulsky.forgetmenot.data.parseReminders
import com.programulsky.forgetmenot.domain.ContentRules
import com.programulsky.forgetmenot.domain.Item
import com.programulsky.forgetmenot.domain.Priority
import com.programulsky.forgetmenot.domain.QuickWhen
import com.programulsky.forgetmenot.domain.Reminders
import com.programulsky.forgetmenot.domain.Search
import com.programulsky.forgetmenot.ui.Format
import com.programulsky.forgetmenot.ui.MainViewModel
import com.programulsky.forgetmenot.ui.Navigator
import com.programulsky.forgetmenot.ui.components.CategoryPicker
import com.programulsky.forgetmenot.ui.components.Chip
import com.programulsky.forgetmenot.ui.components.TagEditor
import com.programulsky.forgetmenot.ui.components.TextDialog
import com.programulsky.forgetmenot.ui.theme.LocalPalette
import java.time.Instant

private const val NO_DEADLINE = -1L

/** Списки в сохраняемом состоянии экрана — одной строкой (как и напоминания): разделитель не встречается в тексте. */
private const val SEP = "\u001F"

private fun joined(list: List<String>): String = list.joinToString(SEP)

private fun split(text: String): List<String> = if (text.isEmpty()) emptyList() else text.split(SEP)

/**
 * Создание и правка. Обязательное поле одно — заголовок; остальное
 * предзаполнено, и запись создаётся, ничего больше не трогая: главное —
 * успеть записать, пока не забыл.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun EditorScreen(vm: MainViewModel, id: String?, nav: Navigator, categoryId: String? = null) {
    val items by vm.items.collectAsStateWithLifecycle()
    val list = items
    Box(Modifier.fillMaxSize()) {
        when {
            list == null -> Unit
            id == null -> EditorForm(vm, null, nav, categoryId)
            else -> {
                val existing = list.firstOrNull { it.id == id }
                if (existing != null) EditorForm(vm, existing, nav, null)
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
private fun EditorForm(vm: MainViewModel, existing: Item?, nav: Navigator, categoryId: String?) {
    val context = LocalContext.current
    val p = LocalPalette.current
    val settings by vm.settings.collectAsStateWithLifecycle()
    val categories by vm.categories.collectAsStateWithLifecycle()
    val items by vm.items.collectAsStateWithLifecycle()
    val openedAt = remember { Instant.now() }

    var title by rememberSaveable { mutableStateOf(existing?.title.orEmpty()) }
    var body by rememberSaveable { mutableStateOf(existing?.body.orEmpty()) }
    var deadline by rememberSaveable {
        mutableLongStateOf(
            when {
                existing == null -> QuickWhen.default(openedAt).toEpochMilli()
                else -> existing.deadlineAt?.toEpochMilli() ?: NO_DEADLINE
            },
        )
    }
    var priority by rememberSaveable { mutableStateOf((existing?.priority ?: Priority.NORMAL).wire) }
    var reminders by rememberSaveable {
        mutableStateOf(
            (existing?.reminders?.takeIf { it.isNotEmpty() } ?: Reminders.DEFAULT_OFFSETS).joinToString(","),
        )
    }
    var categoryIds by rememberSaveable {
        mutableStateOf(joined(existing?.categoryIds ?: listOfNotNull(categoryId)))
    }
    var tags by rememberSaveable { mutableStateOf(joined(existing?.tags.orEmpty())) }
    var newCategory by remember { mutableStateOf(false) }
    var categoryError by remember { mutableStateOf<String?>(null) }
    var showIntro by remember { mutableStateOf(false) }
    val chosenCategories = split(categoryIds)
    val chosenTags = split(tags)
    val suggestions = remember(items) { Search.knownTags(items.orEmpty()) }

    val deadlineAt: Instant? = if (deadline == NO_DEADLINE) null else Instant.ofEpochMilli(deadline)
    val offsets = parseReminders(reminders)
    val chosenPriority = Priority.fromWire(priority)
    val canSave = title.isNotBlank()

    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) {
        if (existing == null) runCatching { focus.requestFocus() }
    }

    fun save() {
        if (!canSave) return
        if (existing == null) {
            vm.create(title, body, deadlineAt, chosenPriority, offsets, chosenCategories, chosenTags) { created ->
                // При первой задаче со сроком объясняем, что разрешить, чтобы звонок точно прозвучал.
                if (created.deadlineAt != null && !settings.permissionsIntroShown) {
                    vm.updateSettings { it.copy(permissionsIntroShown = true) }
                    showIntro = true
                } else {
                    nav.back()
                }
            }
        } else {
            vm.put(
                existing.copy(
                    title = title.trim().take(Item.MAX_TITLE),
                    body = body.take(Item.MAX_BODY),
                    deadlineAt = deadlineAt,
                    priority = chosenPriority,
                    reminders = if (deadlineAt == null) emptyList() else Reminders.clean(offsets),
                    categoryIds = chosenCategories,
                    tags = chosenTags,
                    // Новый срок — новый отсчёт: прежний повтор звонка больше не к месту.
                    snoozeAt = if (deadlineAt == existing.deadlineAt) existing.snoozeAt else null,
                    updatedAt = Instant.now(),
                ),
            )
            nav.back()
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(if (existing == null) R.string.editor_new else R.string.editor_edit)) },
                navigationIcon = {
                    IconButton(onClick = { nav.back() }) {
                        Icon(Icons.Filled.Close, contentDescription = stringResource(R.string.cancel))
                    }
                },
                actions = {
                    TextButton(onClick = { save() }, enabled = canSave) {
                        Text(stringResource(if (existing == null) R.string.action_create else R.string.action_save))
                    }
                },
            )
        },
    ) { padding ->
        Column(
            Modifier
                .padding(padding)
                .fillMaxSize()
                .imePadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 8.dp),
        ) {
            OutlinedTextField(
                value = title,
                onValueChange = { title = it.take(Item.MAX_TITLE) },
                label = { Text(stringResource(R.string.field_title)) },
                keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
                maxLines = 4,
                modifier = Modifier.fillMaxWidth().focusRequester(focus),
            )

            EditorSection(stringResource(R.string.field_when))
            val evening = QuickWhen.todayEvening(openedAt)
            val morning = QuickWhen.tomorrowMorning(openedAt)
            val custom = deadlineAt != null && deadlineAt != evening && deadlineAt != morning
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (evening != null) {
                    Chip(
                        stringResource(R.string.when_today_at, Format.time(evening)),
                        selected = deadlineAt == evening,
                        onClick = { deadline = evening.toEpochMilli() },
                    )
                }
                Chip(
                    stringResource(R.string.when_tomorrow_at, Format.time(morning)),
                    selected = deadlineAt == morning,
                    onClick = { deadline = morning.toEpochMilli() },
                )
                Chip(
                    if (custom && deadlineAt != null) Format.deadline(context, deadlineAt, openedAt) else stringResource(R.string.when_pick),
                    selected = custom,
                    onClick = {
                        pickDateTime(context, deadlineAt ?: QuickWhen.default(Instant.now())) { picked ->
                            deadline = picked.toEpochMilli()
                        }
                    },
                )
                Chip(
                    stringResource(R.string.when_none),
                    selected = deadlineAt == null,
                    onClick = { deadline = NO_DEADLINE },
                )
            }

            EditorSection(stringResource(R.string.editor_categories))
            CategoryPicker(
                categories = categories,
                selected = chosenCategories,
                onToggle = { cid ->
                    val next = if (cid in chosenCategories) chosenCategories - cid else chosenCategories + cid
                    categoryIds = joined(next.take(ContentRules.MAX_ITEM_CATEGORIES))
                },
                onNew = {
                    categoryError = null
                    newCategory = true
                },
            )
            categoryError?.let {
                Spacer(Modifier.height(6.dp))
                Text(it, style = MaterialTheme.typography.bodySmall, color = p.burning)
            }

            EditorSection(stringResource(R.string.field_priority))
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                for (option in Priority.entries) {
                    Chip(
                        Format.priority(context, option),
                        selected = option == chosenPriority,
                        onClick = { priority = option.wire },
                    )
                }
            }

            if (deadlineAt != null) {
                EditorSection(stringResource(R.string.field_reminders))
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    for (offset in Reminders.EDITOR_CHOICES) {
                        val on = offset in offsets
                        Chip(
                            Format.reminder(context, offset),
                            selected = on,
                            onClick = {
                                val next = if (on) offsets - offset else offsets + offset
                                reminders = Reminders.clean(next).joinToString(",")
                            },
                        )
                    }
                    Chip(
                        stringResource(R.string.reminders_default),
                        selected = Reminders.clean(offsets) == Reminders.DEFAULT_OFFSETS,
                        onClick = { reminders = Reminders.DEFAULT_OFFSETS.joinToString(",") },
                    )
                }
                if (Reminders.anySilent(deadlineAt, offsets, Instant.now(), chosenPriority, settings.quiet)) {
                    Spacer(Modifier.height(8.dp))
                    Text(
                        stringResource(
                            R.string.hint_quiet_hours,
                            Format.time(settings.quiet.from),
                            Format.time(settings.quiet.to),
                        ),
                        style = MaterialTheme.typography.bodySmall,
                        color = p.ink2,
                    )
                }
                if (offsets.isEmpty()) {
                    Spacer(Modifier.height(8.dp))
                    Text(stringResource(R.string.hint_no_reminders), style = MaterialTheme.typography.bodySmall, color = p.ink2)
                }
            }

            EditorSection(stringResource(R.string.field_body))
            OutlinedTextField(
                value = body,
                onValueChange = { body = it.take(Item.MAX_BODY) },
                placeholder = { Text(stringResource(R.string.field_body_hint)) },
                keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
                minLines = 4,
                modifier = Modifier.fillMaxWidth(),
            )
            Spacer(Modifier.height(6.dp))
            Text(stringResource(R.string.markdown_hint), style = MaterialTheme.typography.bodySmall, color = p.ink2)

            EditorSection(stringResource(R.string.tags))
            TagEditor(chosenTags, suggestions) { next -> tags = joined(next) }
            Spacer(Modifier.height(40.dp))
        }
    }

    if (newCategory) {
        TextDialog(
            title = stringResource(R.string.category_new),
            initial = "",
            label = stringResource(R.string.category_name),
            confirm = stringResource(R.string.action_create),
            maxLength = ContentRules.MAX_CATEGORY_NAME,
            onDismiss = { newCategory = false },
            onConfirm = { name ->
                newCategory = false
                vm.createCategory(name) { created, problem ->
                    if (created != null) {
                        categoryIds = joined(chosenCategories + created.id)
                    } else if (problem == CategoryProblem.TAKEN) {
                        categoryError = context.getString(R.string.category_taken)
                    }
                }
            },
        )
    }

    if (showIntro) {
        AlertDialog(
            onDismissRequest = {
                showIntro = false
                nav.back()
            },
            title = { Text(stringResource(R.string.intro_title)) },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    Text(stringResource(R.string.intro_text), style = MaterialTheme.typography.bodyMedium, color = p.ink2)
                    Spacer(Modifier.height(12.dp))
                    PermissionsPanel(compact = true)
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    showIntro = false
                    nav.back()
                }) { Text(stringResource(R.string.done)) }
            },
        )
    }
}

@Composable
private fun EditorSection(title: String) {
    val p = LocalPalette.current
    Spacer(Modifier.height(22.dp))
    Text(title, style = MaterialTheme.typography.titleSmall, color = p.ink2)
    Spacer(Modifier.height(8.dp))
}
