package com.programulsky.forgetmenot.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.Button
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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.programulsky.forgetmenot.R
import com.programulsky.forgetmenot.data.parseReminders
import com.programulsky.forgetmenot.domain.Alert
import com.programulsky.forgetmenot.domain.Item
import com.programulsky.forgetmenot.domain.Money
import com.programulsky.forgetmenot.domain.MoneyRules
import com.programulsky.forgetmenot.domain.Period
import com.programulsky.forgetmenot.domain.Priority
import com.programulsky.forgetmenot.domain.QuickWhen
import com.programulsky.forgetmenot.domain.Reminders
import com.programulsky.forgetmenot.domain.Repeat
import com.programulsky.forgetmenot.domain.ServerField
import com.programulsky.forgetmenot.domain.ServerGrouping
import com.programulsky.forgetmenot.domain.ServerInfo
import com.programulsky.forgetmenot.domain.ServerRules
import com.programulsky.forgetmenot.domain.ServerSpecs
import com.programulsky.forgetmenot.domain.SpecSlot
import com.programulsky.forgetmenot.domain.Specs
import com.programulsky.forgetmenot.ui.Format
import com.programulsky.forgetmenot.ui.MainViewModel
import com.programulsky.forgetmenot.ui.Navigator
import com.programulsky.forgetmenot.ui.components.Chip
import com.programulsky.forgetmenot.ui.components.Segmented
import com.programulsky.forgetmenot.ui.components.ServerRow
import com.programulsky.forgetmenot.ui.components.approxMonthly
import com.programulsky.forgetmenot.ui.components.emptyTitle
import com.programulsky.forgetmenot.ui.theme.LocalPalette
import java.time.Instant

/**
 * Раздел «Серверы» (этап 8): группы как на карте в Obsidian — назначение →
 * хостинг → серверы, у каждой группы сумма в месяц; можно разложить и по
 * хостингу, и по стране. Сервер — запись-платёж с карточкой: напоминания,
 * «Оплачено» и траты — те же, что у платежей.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ServersScreen(vm: MainViewModel, nav: Navigator) {
    val items by vm.items.collectAsStateWithLifecycle()
    val now by vm.now.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val p = LocalPalette.current
    var grouping by rememberSaveable { mutableStateOf(ServerGrouping.GROUP.name) }
    val by = ServerGrouping.entries.firstOrNull { it.name == grouping } ?: ServerGrouping.GROUP
    val list = items.orEmpty()
    val view = remember(list, by) { ServerRules.view(list, by) }
    val options = listOf(
        stringResource(R.string.servers_by_group),
        stringResource(R.string.servers_by_hosting),
        stringResource(R.string.servers_by_location),
    )
    val inactiveTitle = stringResource(R.string.servers_inactive)

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.servers_title)) },
                navigationIcon = {
                    IconButton(onClick = { nav.back() }) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(R.string.back))
                    }
                },
            )
        },
    ) { padding ->
        LazyColumn(Modifier.padding(padding).fillMaxSize(), contentPadding = PaddingValues(bottom = 32.dp)) {
            item(key = "top") {
                Button(onClick = { nav.newServer() }, modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp)) {
                    Text(stringResource(R.string.servers_new))
                }
                if (view.count + view.inactive.size == 0) {
                    Text(
                        stringResource(R.string.servers_empty),
                        style = MaterialTheme.typography.bodyLarge,
                        color = p.ink2,
                        modifier = Modifier.padding(20.dp),
                    )
                } else {
                    Row(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            context.resources.getQuantityString(R.plurals.servers_count, view.count, view.count),
                            style = MaterialTheme.typography.bodyMedium,
                            color = p.ink2,
                            modifier = Modifier.weight(1f),
                        )
                        if (ServerRules.hasTotals(view.monthly)) {
                            Text(
                                stringResource(R.string.servers_month_total, MoneyRules.formatTotals(view.monthly)),
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = FontWeight.SemiBold,
                                color = p.ink,
                            )
                        }
                    }
                    Segmented(
                        options = options,
                        selected = by.ordinal,
                        onSelect = { grouping = ServerGrouping.entries[it].name },
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                    )
                }
            }
            for (g in view.groups) {
                item(key = "g:" + g.key) {
                    GroupHeader(
                        title = g.title.ifEmpty { emptyTitle(context, by.first) },
                        count = g.servers.size,
                        sum = if (ServerRules.hasTotals(g.monthly)) {
                            context.getString(R.string.servers_month_total, MoneyRules.formatTotals(g.monthly))
                        } else {
                            null
                        },
                    )
                }
                for (sub in g.subgroups) {
                    item(key = "s:" + g.key + "\u001F" + sub.key) {
                        SubgroupHeader(
                            title = sub.title.ifEmpty { emptyTitle(context, by.second) },
                            sum = if (g.subgroups.size > 1 && ServerRules.hasTotals(sub.monthly)) {
                                context.getString(R.string.servers_month_total, MoneyRules.formatTotals(sub.monthly))
                            } else {
                                null
                            },
                        )
                    }
                    items(sub.servers, key = { "r:" + it.id }) { server -> ServerRow(server, by, now) { nav.open(server.id) } }
                }
            }
            if (view.inactive.isNotEmpty()) {
                item(key = "inactive") { GroupHeader(inactiveTitle, view.inactive.size, null, muted = true) }
                items(view.inactive, key = { "i:" + it.id }) { server -> ServerRow(server, by, now) { nav.open(server.id) } }
            }
        }
    }
}

@Composable
private fun GroupHeader(title: String, count: Int, sum: String?, muted: Boolean = false) {
    val p = LocalPalette.current
    Row(
        Modifier.fillMaxWidth().padding(start = 20.dp, end = 20.dp, top = 22.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            title,
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.SemiBold,
            color = if (muted) p.ink2 else p.ink,
        )
        Spacer(Modifier.width(8.dp))
        Text(count.toString(), style = MaterialTheme.typography.titleSmall, color = p.ink3, modifier = Modifier.weight(1f))
        if (sum != null) {
            Text(sum, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold, color = p.ink2)
        }
    }
}

@Composable
private fun SubgroupHeader(title: String, sum: String?) {
    val p = LocalPalette.current
    Row(
        Modifier
            .fillMaxWidth()
            .background(p.surface2)
            .padding(horizontal = 20.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            title,
            style = MaterialTheme.typography.labelLarge,
            color = p.ink2,
            modifier = Modifier.weight(1f),
        )
        if (sum != null) Text(sum, style = MaterialTheme.typography.labelMedium, color = p.ink3)
    }
}

/**
 * Новый сервер, правка сервера или платёж, который делают сервером (тогда его
 * сумма, срок и напоминания уже заполнены).
 */
@Composable
fun ServerEditorScreen(vm: MainViewModel, id: String?, nav: Navigator) {
    val items by vm.items.collectAsStateWithLifecycle()
    val list = items
    Box(Modifier.fillMaxSize()) {
        when {
            list == null -> Unit
            id == null -> ServerForm(vm, null, nav)
            else -> list.firstOrNull { it.id == id }?.let { ServerForm(vm, it, nav) }
        }
    }
}

/** Период оплаты в сохраняемом состоянии: имя периода, «custom» — прежний другой повтор, «» — без повтора. */
private const val CUSTOM = "custom"

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
private fun ServerForm(vm: MainViewModel, existing: Item?, nav: Navigator) {
    val context = LocalContext.current
    val p = LocalPalette.current
    val items by vm.items.collectAsStateWithLifecycle()
    val openedAt = remember { Instant.now() }
    val info = existing?.server ?: ServerRules.EMPTY

    var title by rememberSaveable { mutableStateOf(existing?.title.orEmpty()) }
    var group by rememberSaveable { mutableStateOf(info.group) }
    var hosting by rememberSaveable { mutableStateOf(info.hosting) }
    var location by rememberSaveable { mutableStateOf(info.location) }
    var ip by rememberSaveable { mutableStateOf(info.ip) }
    // Характеристики — полями (0.10.1); в записи — прежней одной строкой.
    val initialSpecs = remember { Specs.split(info.specs) }
    var cpu by rememberSaveable { mutableStateOf(initialSpecs.cpu) }
    var ram by rememberSaveable { mutableStateOf(initialSpecs.ram) }
    var ssd by rememberSaveable { mutableStateOf(initialSpecs.ssd) }
    var gpu by rememberSaveable { mutableStateOf(initialSpecs.gpu) }
    var specsRest by rememberSaveable { mutableStateOf(initialSpecs.rest) }
    var panel by rememberSaveable { mutableStateOf(info.panel) }
    var amountText by rememberSaveable { mutableStateOf(existing?.money?.let { MoneyRules.input(it.amount) }.orEmpty()) }
    var currency by rememberSaveable { mutableStateOf(existing?.money?.currency ?: "RUB") }
    var period by rememberSaveable {
        mutableStateOf(
            when {
                existing == null -> Period.MONTH.name
                existing.repeat == null -> ""
                else -> ServerRules.periodOf(existing.repeat)?.name ?: CUSTOM
            },
        )
    }
    var deadline by rememberSaveable {
        mutableLongStateOf((existing?.deadlineAt ?: QuickWhen.tomorrowMorning(openedAt)).toEpochMilli())
    }
    var reminders by rememberSaveable {
        mutableStateOf((existing?.reminders?.takeIf { it.isNotEmpty() } ?: MoneyRules.PAYMENT_OFFSETS).joinToString(","))
    }
    var alert by rememberSaveable { mutableStateOf((existing?.alert ?: Alert.QUIET).wire) }
    var body by rememberSaveable { mutableStateOf(existing?.body.orEmpty()) }

    val amount = MoneyRules.parse(amountText)
    val amountBad = amountText.isNotBlank() && amount == null
    val panelBad = panel.isNotBlank() && !ServerRules.validLink(panel)
    val canSave = title.isNotBlank() && !amountBad && !panelBad
    val deadlineAt = Instant.ofEpochMilli(deadline)
    val offsets = parseReminders(reminders)
    val chosenAlert = Alert.fromWire(alert)
    val known = remember(items) {
        val all = items.orEmpty()
        Triple(
            ServerRules.knownValues(all, ServerField.GROUP),
            ServerRules.knownValues(all, ServerField.HOSTING),
            ServerRules.knownValues(all, ServerField.LOCATION),
        )
    }

    /** Сумма появилась у сервера без оплаты — помесячно, со следующего утра, как новый платёж. */
    fun onAmount(text: String) {
        val had = MoneyRules.parse(amountText) != null
        val parsed = MoneyRules.parse(text)
        amountText = text
        if (parsed != null && Regex("[$€]|usd|eur|долл|евро", RegexOption.IGNORE_CASE).containsMatchIn(text)) {
            currency = parsed.second
        }
        if (!had && parsed != null && existing?.money == null) {
            if (period.isEmpty() && existing?.repeat == null) period = Period.MONTH.name
            if (existing != null && existing.deadlineAt == null) deadline = QuickWhen.tomorrowMorning(Instant.now()).toEpochMilli()
        }
    }

    /** Правило с якорем: новый период или новый срок — расписание от срока, иначе прежнее. */
    fun repeatToSave(): Repeat? {
        val before = existing?.repeat
        if (period.isEmpty()) return null
        if (period == CUSTOM) return if (before != null && deadlineAt != existing?.deadlineAt) before.copy(anchor = deadlineAt) else before
        val chosen = Period.entries.firstOrNull { it.name == period } ?: return before
        if (before != null && before.freq == chosen.freq && before.every == chosen.every && deadlineAt == existing?.deadlineAt) return before
        return Repeat(chosen.freq, chosen.every, emptyList(), deadlineAt)
    }

    fun save() {
        if (!canSave) return
        val money = amount?.let { (cents, _) ->
            Money(cents, currency, existing?.money?.category ?: "server", existing?.money?.of)
        }
        val due = if (money != null) deadlineAt else null
        val repeat = if (money != null) repeatToSave() else null
        val specs = ServerSpecs(cpu, ram, ssd, gpu, specsRest)
        // Поля не трогали — строка остаётся как была записана («1/1/30» не переписывается).
        val specsText = if (specs == initialSpecs) info.specs else Specs.join(specs)
        val server = ServerInfo(group, hosting, location, ip, specsText, panel.trim())
        val chosenOffsets = if (money != null) Reminders.clean(offsets) else emptyList()
        if (existing == null) {
            vm.create(
                title, body, due, Priority.NORMAL, chosenOffsets,
                repeat = repeat,
                money = money,
                alert = chosenAlert,
                server = server,
            ) { nav.back() }
        } else {
            vm.put(
                existing.copy(
                    title = title.trim().take(Item.MAX_TITLE),
                    body = body.take(Item.MAX_BODY),
                    deadlineAt = due,
                    reminders = chosenOffsets,
                    repeat = repeat,
                    money = money,
                    alert = chosenAlert,
                    server = server,
                    // Новый срок — новый отсчёт: прежний повтор звонка больше не к месту.
                    snoozeAt = if (due == existing.deadlineAt) existing.snoozeAt else null,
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
                                existing?.server != null -> R.string.server_title
                                existing != null -> R.string.server_make
                                else -> R.string.servers_new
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
                label = { Text(stringResource(R.string.server_name)) },
                placeholder = { Text("NL-1 Remnawave") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            ServerHint(stringResource(R.string.server_name_hint))

            InfoField(stringResource(R.string.server_group), stringResource(R.string.server_group_placeholder), group, ServerRules.MAX_NAME, known.first) { group = it }
            InfoField(stringResource(R.string.server_hosting), stringResource(R.string.server_hosting_placeholder), hosting, ServerRules.MAX_NAME, known.second) { hosting = it }
            InfoField(stringResource(R.string.server_location), stringResource(R.string.server_location_placeholder), location, ServerRules.MAX_NAME, known.third) { location = it }
            InfoField(stringResource(R.string.server_ip), stringResource(R.string.server_ip_placeholder), ip, ServerRules.MAX_LINE, emptyList(), KeyboardType.Uri) { ip = it }
            // Характеристики полями (0.10.1): CPU и RAM, SSD и GPU — по два в ряд.
            Spacer(Modifier.height(12.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                SpecField(stringResource(R.string.server_cpu), "2", cpu, SpecSlot.CPU.max, Modifier.weight(1f)) { cpu = it }
                SpecField(stringResource(R.string.server_ram), "4", ram, SpecSlot.RAM.max, Modifier.weight(1f)) { ram = it }
            }
            Spacer(Modifier.height(8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                SpecField(stringResource(R.string.server_ssd), "60", ssd, SpecSlot.SSD.max, Modifier.weight(1f)) { ssd = it }
                SpecField(
                    stringResource(R.string.server_gpu),
                    stringResource(R.string.server_gpu_placeholder),
                    gpu,
                    SpecSlot.GPU.max,
                    Modifier.weight(1f),
                ) { gpu = it }
            }
            // «Другое» — только если до 0.10.1 записано так, что по полям не разобрать.
            if (initialSpecs.rest.isNotEmpty()) {
                InfoField(
                    stringResource(R.string.server_specs_other),
                    "",
                    specsRest,
                    maxOf(Specs.MAX_REST, initialSpecs.rest.length),
                    emptyList(),
                ) { specsRest = it }
            }
            ServerHint(stringResource(R.string.server_specs_hint))
            InfoField(stringResource(R.string.server_panel), "https://", panel, ServerRules.MAX_LINK, emptyList(), KeyboardType.Uri, isError = panelBad) { panel = it }
            if (panelBad) ServerHint(stringResource(R.string.server_panel_bad), error = true)
            ServerHint(stringResource(R.string.server_secrets_hint))

            Spacer(Modifier.height(26.dp))
            Text(stringResource(R.string.server_payment), style = MaterialTheme.typography.titleMedium, color = p.ink)
            Spacer(Modifier.height(8.dp))
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = amountText,
                    onValueChange = { onAmount(it.take(30)) },
                    label = { Text(stringResource(R.string.server_cost)) },
                    placeholder = { Text("900") },
                    isError = amountBad,
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                    modifier = Modifier.weight(1f),
                )
                for (c in MoneyRules.CURRENCIES) {
                    Chip(MoneyRules.sign(c), selected = currency == c, onClick = { currency = c })
                }
            }
            ServerHint(stringResource(if (amountBad) R.string.amount_bad else R.string.server_cost_hint), error = amountBad)

            if (amount != null) {
                ServerSection(stringResource(R.string.server_period))
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    for (option in Period.entries) {
                        Chip(periodLabel(option), selected = period == option.name, onClick = { period = option.name })
                    }
                    val before = existing?.repeat
                    if (before != null && ServerRules.isCustom(before)) {
                        Chip(
                            Format.repeatText(context, before.copy(anchor = deadlineAt)),
                            selected = period == CUSTOM,
                            onClick = { period = CUSTOM },
                        )
                    }
                }
                val approx = approxMonthly(context, Money(amount.first, currency), repeatToSave())
                when {
                    period.isEmpty() -> ServerHint(stringResource(R.string.server_period_none))
                    approx != null -> ServerHint(approx)
                }

                ServerSection(stringResource(R.string.server_next_payment))
                val morning = QuickWhen.tomorrowMorning(openedAt)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Chip(
                        stringResource(R.string.when_tomorrow_at, Format.time(morning)),
                        selected = deadlineAt == morning,
                        onClick = { deadline = morning.toEpochMilli() },
                    )
                    Chip(
                        if (deadlineAt != morning) Format.deadline(context, deadlineAt, openedAt) else stringResource(R.string.when_pick),
                        selected = deadlineAt != morning,
                        onClick = { pickDateTime(context, deadlineAt) { picked -> deadline = picked.toEpochMilli() } },
                    )
                }

                ServerSection(stringResource(R.string.field_reminders))
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    for (offset in MoneyRules.PAYMENT_CHOICES) {
                        val on = offset in offsets
                        Chip(
                            Format.reminder(context, offset),
                            selected = on,
                            onClick = { reminders = Reminders.clean(if (on) offsets - offset else offsets + offset).joinToString(",") },
                        )
                    }
                }
                if (offsets.isEmpty()) ServerHint(stringResource(R.string.hint_no_reminders))
                ServerSection(stringResource(R.string.field_alert))
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Chip(stringResource(R.string.alert_ring), selected = chosenAlert == Alert.RING, onClick = { alert = Alert.RING.wire })
                    Chip(stringResource(R.string.alert_quiet), selected = chosenAlert == Alert.QUIET, onClick = { alert = Alert.QUIET.wire })
                }
                if (chosenAlert == Alert.QUIET) ServerHint(stringResource(R.string.alert_quiet_hint))
            }

            ServerSection(stringResource(R.string.server_notes))
            OutlinedTextField(
                value = body,
                onValueChange = { body = it.take(Item.MAX_BODY) },
                placeholder = { Text(stringResource(R.string.server_notes_placeholder)) },
                keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
                minLines = 3,
                modifier = Modifier.fillMaxWidth(),
            )
            ServerHint(stringResource(R.string.markdown_hint))
            Spacer(Modifier.height(40.dp))
        }
    }
}

@Composable
private fun periodLabel(period: Period): String = stringResource(
    when (period) {
        Period.MONTH -> R.string.period_month
        Period.QUARTER -> R.string.period_quarter
        Period.HALF -> R.string.period_half
        Period.YEAR -> R.string.period_year
    },
)

/** Поле сведений о сервере; под ним — то, что уже вписано у других серверов (частое сначала). */
/** Поле характеристик: короткое, без заглавной буквы; «/» — разделитель строки, в значении его нет. */
@Composable
private fun SpecField(label: String, placeholder: String, value: String, max: Int, modifier: Modifier, onChange: (String) -> Unit) {
    OutlinedTextField(
        value = value,
        onValueChange = { onChange(it.replace('/', ' ').take(max)) },
        label = { Text(label) },
        placeholder = { Text(placeholder) },
        singleLine = true,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Text, capitalization = KeyboardCapitalization.None),
        modifier = modifier,
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun InfoField(
    label: String,
    placeholder: String,
    value: String,
    max: Int,
    known: List<String>,
    keyboard: KeyboardType = KeyboardType.Text,
    isError: Boolean = false,
    onChange: (String) -> Unit,
) {
    // Пустое поле — уже вписанное у других серверов: «Hostoff» и «hostoff» не разъедутся по двум группам.
    val hints = known.take(6)
    Spacer(Modifier.height(12.dp))
    OutlinedTextField(
        value = value,
        onValueChange = { onChange(it.take(max)) },
        label = { Text(label) },
        placeholder = { Text(placeholder) },
        singleLine = true,
        isError = isError,
        keyboardOptions = KeyboardOptions(
            keyboardType = keyboard,
            capitalization = if (keyboard == KeyboardType.Text) KeyboardCapitalization.Sentences else KeyboardCapitalization.None,
        ),
        modifier = Modifier.fillMaxWidth(),
    )
    if (hints.isNotEmpty() && value.isBlank()) {
        Spacer(Modifier.height(6.dp))
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            for (hint in hints) Chip(hint, selected = false, onClick = { onChange(hint) })
        }
    }
}

@Composable
private fun ServerSection(title: String) {
    val p = LocalPalette.current
    Spacer(Modifier.height(20.dp))
    Text(title, style = MaterialTheme.typography.titleSmall, color = p.ink2)
    Spacer(Modifier.height(8.dp))
}

@Composable
private fun ServerHint(text: String, error: Boolean = false) {
    val p = LocalPalette.current
    Spacer(Modifier.height(6.dp))
    Text(text, style = MaterialTheme.typography.bodySmall, color = if (error) p.burning else p.ink2)
}
