package com.programulsky.forgetmenot.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.programulsky.forgetmenot.R
import com.programulsky.forgetmenot.data.CategoryProblem
import com.programulsky.forgetmenot.data.parseReminders
import com.programulsky.forgetmenot.domain.AiRequest
import com.programulsky.forgetmenot.domain.AiRules
import com.programulsky.forgetmenot.domain.Alert
import com.programulsky.forgetmenot.domain.AppTime
import com.programulsky.forgetmenot.domain.CalendarDays
import com.programulsky.forgetmenot.domain.ContentRules
import com.programulsky.forgetmenot.domain.EditorKind
import com.programulsky.forgetmenot.domain.EditorRules
import com.programulsky.forgetmenot.domain.Freq
import com.programulsky.forgetmenot.domain.Item
import com.programulsky.forgetmenot.domain.Money
import com.programulsky.forgetmenot.domain.MoneyRules
import com.programulsky.forgetmenot.domain.Priority
import com.programulsky.forgetmenot.domain.QuickWhen
import com.programulsky.forgetmenot.domain.Reminders
import com.programulsky.forgetmenot.domain.Repeat
import com.programulsky.forgetmenot.domain.RepeatRules
import com.programulsky.forgetmenot.domain.Search
import com.programulsky.forgetmenot.ui.Format
import com.programulsky.forgetmenot.ui.MainViewModel
import com.programulsky.forgetmenot.ui.Navigator
import com.programulsky.forgetmenot.ui.components.AiEditorFields
import com.programulsky.forgetmenot.ui.components.CategoryPicker
import com.programulsky.forgetmenot.ui.components.Chip
import com.programulsky.forgetmenot.ui.components.Segmented
import com.programulsky.forgetmenot.ui.components.TagEditor
import com.programulsky.forgetmenot.ui.components.TextDialog
import com.programulsky.forgetmenot.ui.theme.LocalPalette
import java.time.Instant
import java.time.LocalDate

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
fun EditorScreen(
    vm: MainViewModel,
    id: String?,
    nav: Navigator,
    categoryId: String? = null,
    day: LocalDate? = null,
    payment: Boolean = false,
    note: Boolean = false,
) {
    val items by vm.items.collectAsStateWithLifecycle()
    val list = items
    Box(Modifier.fillMaxSize()) {
        when {
            list == null -> Unit
            id == null -> EditorForm(vm, null, nav, categoryId, day, payment, note)
            else -> {
                val existing = list.firstOrNull { it.id == id }
                if (existing != null) EditorForm(vm, existing, nav, null, null, false, false)
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
private fun EditorForm(
    vm: MainViewModel,
    existing: Item?,
    nav: Navigator,
    categoryId: String?,
    day: LocalDate?,
    /** Новый платёж (из раздела «Платежи»): завтра в 10:00, напоминания как в боте, тихо. */
    payment: Boolean,
    /** Новая заметка (из раздела «Заметки»): без срока. */
    note: Boolean,
) {
    val context = LocalContext.current
    val p = LocalPalette.current
    val settings by vm.settings.collectAsStateWithLifecycle()
    val categories by vm.categories.collectAsStateWithLifecycle()
    val items by vm.items.collectAsStateWithLifecycle()
    val ai by vm.ai.collectAsStateWithLifecycle()
    val openedAt = remember { Instant.now() }
    LaunchedEffect(Unit) { vm.refreshAi() }

    var title by rememberSaveable { mutableStateOf(existing?.title.orEmpty()) }
    var body by rememberSaveable { mutableStateOf(existing?.body.orEmpty()) }
    var deadline by rememberSaveable {
        mutableLongStateOf(
            when {
                // Из календаря — на выбранный день.
                existing == null && payment -> QuickWhen.tomorrowMorning(openedAt).toEpochMilli()
                existing == null && note -> NO_DEADLINE
                existing == null && day != null -> CalendarDays.defaultOnDay(day, openedAt).toEpochMilli()
                existing == null -> QuickWhen.default(openedAt).toEpochMilli()
                else -> existing.deadlineAt?.toEpochMilli() ?: NO_DEADLINE
            },
        )
    }
    var ruleText by rememberSaveable { mutableStateOf(encodeRule(existing?.repeat?.let { RuleDraft(it.freq, it.every, it.days) })) }
    var priority by rememberSaveable { mutableStateOf((existing?.priority ?: Priority.NORMAL).wire) }
    var reminders by rememberSaveable {
        mutableStateOf(
            (
                existing?.reminders?.takeIf { it.isNotEmpty() }
                    ?: if (existing == null && payment) MoneyRules.PAYMENT_OFFSETS else Reminders.DEFAULT_OFFSETS
                ).joinToString(","),
        )
    }
    var amountText by rememberSaveable { mutableStateOf(existing?.money?.let { MoneyRules.input(it.amount) }.orEmpty()) }
    var currency by rememberSaveable { mutableStateOf(existing?.money?.currency ?: "RUB") }
    var spendCategory by rememberSaveable { mutableStateOf(existing?.money?.category ?: "other") }
    var alert by rememberSaveable {
        mutableStateOf((existing?.alert ?: if (existing == null && payment) Alert.QUIET else Alert.RING).wire)
    }
    var categoryIds by rememberSaveable {
        mutableStateOf(joined(existing?.categoryIds ?: listOfNotNull(categoryId)))
    }
    var tags by rememberSaveable { mutableStateOf(joined(existing?.tags.orEmpty())) }
    // Запрос к ИИ (этап 7): текст и модель; пусто — модель по умолчанию.
    var aiPrompt by rememberSaveable { mutableStateOf(existing?.ai?.prompt.orEmpty()) }
    var aiProvider by rememberSaveable { mutableStateOf(existing?.ai?.provider.orEmpty()) }
    // Глубокий анализ (0.8.1) — только для своей нейросети.
    var aiDeep by rememberSaveable { mutableStateOf(existing?.ai?.mode == AiRules.DEEP) }
    // Вид записи (0.10.0): у каждого свои поля, остальное — в «Дополнительно».
    var kindName by rememberSaveable { mutableStateOf(EditorKind.of(existing, payment, note).name) }
    val kind = EditorKind.valueOf(kindName)
    // Срок, который был до перехода в заметку, — вернётся, если передумали.
    var lastDeadline by rememberSaveable { mutableLongStateOf(deadline) }
    // «Дополнительно» открыто сразу, если там уже что-то задано.
    var more by rememberSaveable { mutableStateOf(EditorRules.moreOpen(existing, EditorKind.of(existing, payment, note))) }
    var newCategory by remember { mutableStateOf(false) }
    var categoryError by remember { mutableStateOf<String?>(null) }
    var showIntro by remember { mutableStateOf(false) }
    val chosenCategories = split(categoryIds)
    val chosenTags = split(tags)
    val suggestions = remember(items) { Search.knownTags(items.orEmpty()) }

    val deadlineAt: Instant? = if (deadline == NO_DEADLINE) null else Instant.ofEpochMilli(deadline)
    val rule = decodeRule(ruleText)
    val offsets = parseReminders(reminders)
    val chosenPriority = Priority.fromWire(priority)
    val amount = MoneyRules.parse(amountText)
    val amountBad = amountText.isNotBlank() && amount == null
    val chosenAlert = Alert.fromWire(alert)
    // Платёж без суммы — не платёж: сохранить не даём, подсказка под полем.
    val needsAmount = kind == EditorKind.PAYMENT && amount == null
    val canSave = title.isNotBlank() && !amountBad && !needsAmount
    // У заметки срока нет, даже если до этого его выбирали.
    val deadlineToSave: Instant? = if (kind == EditorKind.NOTE) null else deadlineAt

    fun moneyToSave(): Money? =
        if (kind != EditorKind.PAYMENT) null else amount?.let { (cents, _) -> Money(cents, currency, spendCategory, existing?.money?.of) }

    /** Другой вид записи: заметка — без срока, задача и платёж — со сроком. */
    fun switchKind(next: EditorKind) {
        if (next == kind) return
        if (next == EditorKind.NOTE) {
            if (deadline != NO_DEADLINE) lastDeadline = deadline
            deadline = NO_DEADLINE
        } else if (deadline == NO_DEADLINE) {
            deadline = when {
                lastDeadline != NO_DEADLINE -> lastDeadline
                next == EditorKind.PAYMENT -> QuickWhen.tomorrowMorning(openedAt).toEpochMilli()
                else -> QuickWhen.default(Instant.now()).toEpochMilli()
            }
        }
        // Новый платёж — как в боте: тихо и напоминания за 3 дня, за день и в день.
        if (existing == null && next == EditorKind.PAYMENT) {
            if (Reminders.clean(offsets) == Reminders.DEFAULT_OFFSETS) reminders = MoneyRules.PAYMENT_OFFSETS.joinToString(",")
            alert = Alert.QUIET.wire
        } else if (existing == null && kind == EditorKind.PAYMENT) {
            if (Reminders.clean(offsets) == MoneyRules.PAYMENT_OFFSETS) reminders = Reminders.DEFAULT_OFFSETS.joinToString(",")
            alert = Alert.RING.wire
        }
        kindName = next.name
    }

    /** Сумма впервые появилась у новой записи — это платёж: тихо и напоминания как в боте. */
    fun onAmount(text: String) {
        val was = MoneyRules.parse(amountText) != null
        val parsed = MoneyRules.parse(text)
        amountText = text
        if (parsed != null && Regex("[$€]|usd|eur|долл|евро", RegexOption.IGNORE_CASE).containsMatchIn(text)) {
            currency = parsed.second
        }
        if (existing == null && !was && parsed != null) {
            if (Reminders.clean(offsets) == Reminders.DEFAULT_OFFSETS) reminders = MoneyRules.PAYMENT_OFFSETS.joinToString(",")
            alert = Alert.QUIET.wire
        }
    }

    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) {
        if (existing == null) runCatching { focus.requestFocus() }
    }

    /**
     * Правило с якорем: новое правило или новый срок — расписание начинается от
     * срока, а без правок остаётся прежним (с перенесённым разом — тоже).
     */
    fun repeatToSave(): Repeat? {
        val due = deadlineToSave ?: return null
        val draft = rule ?: return null
        val before = existing?.repeat
        if (before != null && RuleDraft(before.freq, before.every, before.days) == draft && due == existing?.deadlineAt) return before
        return Repeat(draft.freq, draft.every, draft.days, due)
    }

    /** Режим запроса: глубокий — только если галочка стоит и модель своя. */
    fun aiModeToSave(): String =
        AiRules.modeToSave(aiDeep, aiProvider.ifEmpty { null }, ai, existing?.ai, aiPrompt)

    /**
     * Запрос к ИИ: пустой текст — запроса нет. id и время даёт хранилище: тот же
     * текст, модель и режим — прежний запрос, иначе — новый, и ИИ ответит заново.
     */
    fun aiToSave(): AiRequest? {
        val prompt = aiPrompt.trim()
        if (prompt.isEmpty()) return null
        return AiRequest(
            prompt,
            aiProvider.ifEmpty { null },
            existing?.ai?.id.orEmpty(),
            existing?.ai?.at ?: openedAt,
            mode = aiModeToSave(),
        )
    }

    fun save() {
        if (!canSave) return
        if (existing == null) {
            vm.create(
                title, body, deadlineToSave, chosenPriority, if (deadlineToSave == null) emptyList() else offsets,
                chosenCategories, chosenTags, repeatToSave(),
                moneyToSave(), chosenAlert,
                aiPrompt = aiPrompt.trim().ifEmpty { null },
                aiProvider = aiProvider.ifEmpty { null },
                aiMode = aiModeToSave(),
            ) { created ->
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
                    deadlineAt = deadlineToSave,
                    priority = chosenPriority,
                    reminders = if (deadlineToSave == null) emptyList() else Reminders.clean(offsets),
                    categoryIds = chosenCategories,
                    tags = chosenTags,
                    repeat = repeatToSave(),
                    money = moneyToSave(),
                    alert = chosenAlert,
                    ai = aiToSave(),
                    // Новый срок — новый отсчёт: прежний повтор звонка больше не к месту.
                    snoozeAt = if (deadlineToSave == existing.deadlineAt) existing.snoozeAt else null,
                    updatedAt = Instant.now(),
                ),
            )
            nav.back()
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        stringResource(
                            when {
                                existing != null -> R.string.editor_edit
                                kind == EditorKind.PAYMENT -> R.string.payments_new
                                else -> R.string.editor_new
                            },
                        ),
                    )
                },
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
        val whenBlock: @Composable () -> Unit = {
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
            }
        }
        // Повтор: вид — всегда, дни недели и «раз в N» — в «Дополнительно».
        val repeatBlock: @Composable () -> Unit = {
            if (deadlineAt != null) {
                EditorSection(stringResource(R.string.field_repeat))
                RepeatPicker(rule, deadlineAt, details = more) { ruleText = encodeRule(it) }
            }
        }
        val amountBlock: @Composable () -> Unit = {
            EditorSection(stringResource(R.string.field_amount))
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = amountText,
                    onValueChange = { onAmount(it.take(30)) },
                    placeholder = { Text("590") },
                    isError = amountBad,
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                    modifier = Modifier.weight(1f),
                )
                for (c in MoneyRules.CURRENCIES) {
                    Chip(MoneyRules.sign(c), selected = currency == c, onClick = { currency = c })
                }
            }
            Spacer(Modifier.height(6.dp))
            Text(
                stringResource(
                    when {
                        amountBad -> R.string.amount_bad
                        needsAmount && amountText.isBlank() -> R.string.editor_amount_needed
                        else -> R.string.amount_hint_payment
                    },
                ),
                style = MaterialTheme.typography.bodySmall,
                color = if (amountBad) p.burning else p.ink2,
            )
            EditorSection(stringResource(R.string.field_spend_category))
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                for (code in MoneyRules.CATEGORIES) {
                    Chip(
                        "${MoneyRules.EMOJI[code].orEmpty()} ${Format.spend(context, code)}",
                        selected = spendCategory == code,
                        onClick = { spendCategory = code },
                    )
                }
            }
        }
        val categoriesBlock: @Composable () -> Unit = {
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
        }
        val priorityBlock: @Composable () -> Unit = {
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
        }
        val remindersBlock: @Composable () -> Unit = {
            if (deadlineAt != null) {
                val payments = kind == EditorKind.PAYMENT
                EditorSection(stringResource(R.string.field_reminders))
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    for (offset in if (payments) MoneyRules.PAYMENT_CHOICES else Reminders.EDITOR_CHOICES) {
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
                    val defaults = EditorRules.defaultOffsets(kind)
                    Chip(
                        stringResource(R.string.reminders_default),
                        selected = Reminders.clean(offsets) == defaults,
                        onClick = { reminders = defaults.joinToString(",") },
                    )
                }
                EditorSection(stringResource(R.string.field_alert))
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Chip(stringResource(R.string.alert_ring), selected = chosenAlert == Alert.RING, onClick = { alert = Alert.RING.wire })
                    Chip(stringResource(R.string.alert_quiet), selected = chosenAlert == Alert.QUIET, onClick = { alert = Alert.QUIET.wire })
                }
                if (chosenAlert == Alert.QUIET) {
                    Spacer(Modifier.height(6.dp))
                    Text(stringResource(R.string.alert_quiet_hint), style = MaterialTheme.typography.bodySmall, color = p.ink2)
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
        }
        val bodyBlock: @Composable () -> Unit = {
            EditorSection(stringResource(if (kind == EditorKind.NOTE) R.string.field_note_text else R.string.field_description))
            OutlinedTextField(
                value = body,
                onValueChange = { body = it.take(Item.MAX_BODY) },
                placeholder = { Text(stringResource(R.string.field_body_hint)) },
                keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
                minLines = if (kind == EditorKind.NOTE) 8 else 4,
                modifier = Modifier.fillMaxWidth(),
            )
            Spacer(Modifier.height(6.dp))
            Text(stringResource(R.string.markdown_hint), style = MaterialTheme.typography.bodySmall, color = p.ink2)
        }
        val aiBlock: @Composable () -> Unit = {
            AiEditorFields(
                state = ai,
                prompt = aiPrompt,
                provider = aiProvider,
                had = existing?.ai != null,
                deep = aiDeep,
                onPrompt = { aiPrompt = it },
                onProvider = { aiProvider = it },
                onDeep = { aiDeep = it },
            )
        }
        val tagsBlock: @Composable () -> Unit = {
            EditorSection(stringResource(R.string.tags))
            TagEditor(chosenTags, suggestions) { next -> tags = joined(next) }
        }

        Column(
            Modifier
                .padding(padding)
                .fillMaxSize()
                .imePadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 8.dp),
        ) {
            // Задача | Заметка | Платёж (0.10.0).
            Segmented(
                options = EditorKind.entries.map { stringResource(kindLabel(it)) },
                selected = EditorKind.entries.indexOf(kind),
                onSelect = { switchKind(EditorKind.entries[it]) },
                modifier = Modifier.fillMaxWidth(),
            )
            Spacer(Modifier.height(14.dp))
            OutlinedTextField(
                value = title,
                onValueChange = { title = it.take(Item.MAX_TITLE) },
                label = {
                    Text(
                        stringResource(
                            when (kind) {
                                EditorKind.NOTE -> R.string.field_note_title
                                EditorKind.PAYMENT -> R.string.field_payment_title
                                EditorKind.TASK -> R.string.field_title
                            },
                        ),
                    )
                },
                keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
                maxLines = 4,
                modifier = Modifier.fillMaxWidth().focusRequester(focus),
            )

            when (kind) {
                EditorKind.TASK -> {
                    whenBlock()
                    repeatBlock()
                    priorityBlock()
                    categoriesBlock()
                    bodyBlock()
                }
                EditorKind.NOTE -> {
                    Spacer(Modifier.height(8.dp))
                    Text(stringResource(R.string.editor_note_hint), style = MaterialTheme.typography.bodySmall, color = p.ink2)
                    bodyBlock()
                    categoriesBlock()
                    tagsBlock()
                }
                EditorKind.PAYMENT -> {
                    amountBlock()
                    whenBlock()
                    repeatBlock()
                    categoriesBlock()
                }
            }

            // Редкое — под «Дополнительно»: напоминания, звонок, ИИ, теги.
            Spacer(Modifier.height(18.dp))
            Row(
                Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(10.dp))
                    .clickable { more = !more }
                    .padding(vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    stringResource(if (more) R.string.editor_less else R.string.editor_more),
                    style = MaterialTheme.typography.titleSmall,
                    color = p.accent,
                    modifier = Modifier.weight(1f),
                )
                Icon(
                    if (more) Icons.Filled.KeyboardArrowUp else Icons.Filled.KeyboardArrowDown,
                    contentDescription = null,
                    tint = p.accent,
                )
            }
            if (more) {
                when (kind) {
                    EditorKind.TASK -> {
                        remindersBlock()
                        aiBlock()
                        tagsBlock()
                    }
                    EditorKind.NOTE -> aiBlock()
                    EditorKind.PAYMENT -> {
                        remindersBlock()
                        bodyBlock()
                        priorityBlock()
                        aiBlock()
                        tagsBlock()
                    }
                }
            }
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

// ------------------------------------------------------------------ повтор

/** Правило повтора без якоря — как его выбирают в редакторе. */
private data class RuleDraft(val freq: Freq, val every: Int, val days: List<Int>)

private val WEEKDAYS = listOf(1, 2, 3, 4, 5)

private enum class RepeatKind { NONE, DAY, WEEKDAYS, WEEK, MONTH, YEAR }

private fun kindOf(rule: RuleDraft?): RepeatKind = when {
    rule == null -> RepeatKind.NONE
    rule.freq == Freq.WEEK && rule.every == 1 && rule.days == WEEKDAYS -> RepeatKind.WEEKDAYS
    rule.freq == Freq.DAY -> RepeatKind.DAY
    rule.freq == Freq.WEEK -> RepeatKind.WEEK
    rule.freq == Freq.MONTH -> RepeatKind.MONTH
    else -> RepeatKind.YEAR
}

/** Правило в сохраняемом состоянии экрана — одной строкой: «week|2|1,5», без повтора — пусто. */
private fun encodeRule(rule: RuleDraft?): String =
    if (rule == null) "" else "${rule.freq.wire}|${rule.every}|${rule.days.joinToString(",")}"

private fun decodeRule(text: String): RuleDraft? {
    val parts = text.split("|")
    if (parts.size != 3) return null
    val freq = Freq.fromWire(parts[0]) ?: return null
    val days = if (parts[2].isEmpty()) emptyList() else parts[2].split(",").mapNotNull { it.toIntOrNull() }
    return RuleDraft(freq, parts[1].toIntOrNull() ?: 1, days)
}

/**
 * Выбор повтора: никогда, каждый день, по будням, каждую неделю, каждый месяц,
 * каждый год. В «Дополнительно» ([details]) — ещё дни недели и шаг «раз в N».
 * Время, число месяца и первый раз берутся из срока.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun RepeatPicker(rule: RuleDraft?, deadline: Instant, details: Boolean, onChange: (RuleDraft?) -> Unit) {
    val context = LocalContext.current
    val p = LocalPalette.current
    val kind = kindOf(rule)
    val choices = listOf(
        RepeatKind.NONE to R.string.repeat_none,
        RepeatKind.DAY to R.string.repeat_daily,
        RepeatKind.WEEKDAYS to R.string.repeat_weekdays,
        RepeatKind.WEEK to R.string.repeat_weekly,
        RepeatKind.MONTH to R.string.repeat_monthly,
        RepeatKind.YEAR to R.string.repeat_yearly,
    )
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        for ((choice, label) in choices) {
            Chip(stringResource(label), selected = kind == choice, onClick = {
                onChange(
                    when (choice) {
                        RepeatKind.NONE -> null
                        RepeatKind.DAY -> RuleDraft(Freq.DAY, 1, emptyList())
                        RepeatKind.WEEKDAYS -> RuleDraft(Freq.WEEK, 1, WEEKDAYS)
                        RepeatKind.WEEK -> RuleDraft(Freq.WEEK, 1, listOf(RepeatRules.weekdayOf(deadline)))
                        RepeatKind.MONTH -> RuleDraft(Freq.MONTH, 1, emptyList())
                        RepeatKind.YEAR -> RuleDraft(Freq.YEAR, 1, emptyList())
                    },
                )
            })
        }
    }
    if (rule == null) return
    if (!details) {
        // Коротко — что выбрано; дни недели и «раз в N» — в «Дополнительно».
        Spacer(Modifier.height(8.dp))
        Text(
            Format.repeatText(context, Repeat(rule.freq, rule.every, rule.days, deadline)),
            style = MaterialTheme.typography.bodySmall,
            color = p.ink2,
        )
        return
    }

    if (rule.freq == Freq.WEEK) {
        Spacer(Modifier.height(12.dp))
        val names = remember(context) { Format.weekdayShort(context) }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            for (weekday in 1..7) {
                val on = weekday in rule.days
                Box(
                    Modifier
                        .weight(1f)
                        .height(40.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .background(if (on) p.accent else p.surface2)
                        .toggleable(value = on, role = Role.Checkbox) {
                            // Хотя бы один день остаётся всегда.
                            if (!on || rule.days.size > 1) {
                                onChange(rule.copy(days = if (on) rule.days - weekday else (rule.days + weekday).sorted()))
                            }
                        },
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        names[weekday - 1],
                        style = MaterialTheme.typography.labelLarge,
                        color = if (on) MaterialTheme.colorScheme.onPrimary else p.ink2,
                    )
                }
            }
        }
    }

    Spacer(Modifier.height(8.dp))
    val more = stringResource(R.string.repeat_step_more)
    val less = stringResource(R.string.repeat_step_less)
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        // Шаг меньше — чаще, больше — реже.
        IconButton(
            onClick = { onChange(rule.copy(every = rule.every - 1)) },
            enabled = rule.every > 1,
            modifier = Modifier.semantics { contentDescription = more },
        ) { Text("−", style = MaterialTheme.typography.titleLarge) }
        Text(
            Format.repeatText(context, Repeat(rule.freq, rule.every, rule.days, deadline)),
            style = MaterialTheme.typography.bodyLarge,
            color = p.ink,
            textAlign = TextAlign.Center,
            modifier = Modifier.weight(1f),
        )
        IconButton(
            onClick = { onChange(rule.copy(every = rule.every + 1)) },
            enabled = rule.every < RepeatRules.MAX_EVERY,
            modifier = Modifier.semantics { contentDescription = less },
        ) { Text("+", style = MaterialTheme.typography.titleLarge) }
    }
    if (rule.freq == Freq.MONTH && deadline.atZone(AppTime.ZONE).dayOfMonth > 28) {
        Text(stringResource(R.string.repeat_short_month_hint), style = MaterialTheme.typography.bodySmall, color = p.ink2)
        Spacer(Modifier.height(4.dp))
    }
    Text(stringResource(R.string.repeat_done_hint), style = MaterialTheme.typography.bodySmall, color = p.ink2)
}

@Composable
private fun EditorSection(title: String) {
    val p = LocalPalette.current
    Spacer(Modifier.height(22.dp))
    Text(title, style = MaterialTheme.typography.titleSmall, color = p.ink2)
    Spacer(Modifier.height(8.dp))
}

private fun kindLabel(kind: EditorKind): Int = when (kind) {
    EditorKind.TASK -> R.string.kind_task
    EditorKind.NOTE -> R.string.kind_note
    EditorKind.PAYMENT -> R.string.kind_payment
}
