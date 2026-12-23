package com.programulsky.forgetmenot.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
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
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.programulsky.forgetmenot.R
import com.programulsky.forgetmenot.domain.AppTime
import com.programulsky.forgetmenot.domain.Item
import com.programulsky.forgetmenot.domain.Money
import com.programulsky.forgetmenot.domain.MoneyRules
import com.programulsky.forgetmenot.domain.Totals
import com.programulsky.forgetmenot.ui.Format
import com.programulsky.forgetmenot.ui.MainViewModel
import com.programulsky.forgetmenot.ui.Navigator
import com.programulsky.forgetmenot.ui.components.Chip
import com.programulsky.forgetmenot.ui.components.ItemRow
import com.programulsky.forgetmenot.ui.components.RowActions
import com.programulsky.forgetmenot.ui.components.SectionHeader
import com.programulsky.forgetmenot.ui.components.TaskRow
import com.programulsky.forgetmenot.ui.components.showUndo
import com.programulsky.forgetmenot.ui.components.withMenu
import com.programulsky.forgetmenot.ui.theme.LocalPalette
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.format.TextStyle
import java.util.Locale
import kotlinx.coroutines.launch

private const val HISTORY = 30

/**
 * Платежи и траты (этап 6) — то же, что умел платёжный бот: что платить в
 * ближайшие 30 дней и сколько это, просроченное, «регулярно в месяц ≈», итоги
 * месяца по статьям и история трат. Платёж — запись с суммой и сроком, поэтому
 * он открывается обычной карточкой, а «Оплачено» — это её «Готово».
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun PaymentsScreen(vm: MainViewModel, nav: Navigator) {
    val items by vm.items.collectAsStateWithLifecycle()
    val now by vm.now.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val p = LocalPalette.current
    val snackbar = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    val undo = stringResource(R.string.undo)
    val list = items.orEmpty()
    val overview = remember(list, now) { MoneyRules.overview(list, now) }
    val stats = remember(list, now) { MoneyRules.monthStats(list, now) }
    val history = remember(list) { MoneyRules.expenses(list).take(HISTORY) }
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
    val today = now.atZone(AppTime.ZONE).toLocalDate()
    val month = today.month.getDisplayName(TextStyle.FULL_STANDALONE, Locale.getDefault()) + " " + today.year
    // Строки — здесь, а не внутри LazyColumn: её построитель не @Composable.
    val overdueTitle = stringResource(R.string.payments_overdue)
    val soonTitle = stringResource(R.string.payments_soon)
    val laterTitle = stringResource(R.string.payments_later)

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.payments_title)) },
                navigationIcon = {
                    IconButton(onClick = { nav.back() }) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(R.string.back))
                    }
                },
            )
        },
        snackbarHost = { SnackbarHost(snackbar) },
    ) { padding ->
        LazyColumn(Modifier.padding(padding).fillMaxSize(), contentPadding = PaddingValues(bottom = 32.dp)) {
            item {
                FlowRow(
                    Modifier.padding(horizontal = 20.dp, vertical = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Button(onClick = { nav.newPayment() }) { Text(stringResource(R.string.payments_new)) }
                    OutlinedButton(onClick = { nav.expense() }) { Text(stringResource(R.string.expense_new)) }
                }
                if (overview.monthly.isNotEmpty()) {
                    Text(
                        stringResource(R.string.payments_monthly, MoneyRules.formatTotals(overview.monthly)),
                        style = MaterialTheme.typography.bodyMedium,
                        color = p.ink2,
                        modifier = Modifier.padding(horizontal = 20.dp),
                    )
                }
                if (overview.overdue.isEmpty() && overview.soon.isEmpty() && overview.later.isEmpty()) {
                    Text(
                        stringResource(R.string.payments_empty),
                        style = MaterialTheme.typography.bodyLarge,
                        color = p.ink2,
                        modifier = Modifier.padding(20.dp),
                    )
                }
            }
            section(overdueTitle, overview.overdue, overview.overdueTotal, now, actions, overdue = true)
            section(soonTitle, overview.soon, overview.soonTotal, now, actions)
            section(laterTitle, overview.later, null, now, actions)
            item {
                SectionHeader(stringResource(R.string.stats_title, month))
                Column(
                    Modifier
                        .padding(horizontal = 16.dp)
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(14.dp))
                        .background(p.surface)
                        .padding(14.dp),
                ) {
                    StatsLine(label(stringResource(R.string.stats_spent, "")), stats.spent, strong = true)
                    for ((category, totals) in stats.byCategory) {
                        StatsLine("${MoneyRules.EMOJI[category].orEmpty()} ${Format.spend(context, category)}", totals, sub = true)
                    }
                    StatsLine(label(stringResource(R.string.stats_left, "")), stats.left, strong = true)
                    if (overview.overdueTotal.isNotEmpty()) {
                        StatsLine(label(stringResource(R.string.stats_overdue, "")), overview.overdueTotal, strong = true, warn = true)
                    }
                    StatsLine(label(stringResource(R.string.stats_previous, "")), stats.previous, sub = true)
                }
                SectionHeader(stringResource(R.string.expenses_title), history.size.takeIf { it > 0 })
                if (history.isEmpty()) {
                    Text(
                        stringResource(R.string.expenses_empty),
                        style = MaterialTheme.typography.bodyMedium,
                        color = p.ink2,
                        modifier = Modifier.padding(horizontal = 20.dp),
                    )
                }
            }
            items(history.size, key = { "e:" + history[it].id }) { index ->
                val e = history[index]
                ItemRow(e, now, onClick = { nav.open(e.id) })
            }
        }
    }
}

/** Подпись строки итогов без «: …» — сумма стоит справа. */
private fun label(text: String): String = text.trimEnd(':', ' ', '\u00a0')

private fun LazyListScope.section(
    title: String,
    rows: List<Item>,
    total: Totals?,
    now: Instant,
    actions: RowActions,
    overdue: Boolean = false,
) {
    if (rows.isEmpty()) return
    item(key = "h:$title") { SectionHeader(title, rows.size) }
    items(rows.size, key = { "p:" + rows[it].id }) { index -> TaskRow(rows[index], now, actions) }
    if (total != null) {
        item(key = "t:$title") {
            val p = LocalPalette.current
            Text(
                stringResource(R.string.payments_total, MoneyRules.formatTotals(total)),
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.SemiBold,
                color = if (overdue) p.overdue else p.ink2,
                modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 6.dp),
            )
        }
    }
}

@Composable
private fun StatsLine(text: String, totals: Totals, strong: Boolean = false, sub: Boolean = false, warn: Boolean = false) {
    val p = LocalPalette.current
    val color = when {
        warn -> p.overdue
        sub -> p.ink2
        else -> p.ink
    }
    Row(Modifier.fillMaxWidth().padding(start = if (sub) 14.dp else 0.dp, top = 3.dp, bottom = 3.dp)) {
        Text(text, style = MaterialTheme.typography.bodyMedium, color = color, modifier = Modifier.weight(1f))
        Text(
            MoneyRules.formatTotals(totals),
            style = MaterialTheme.typography.bodyMedium,
            fontWeight = if (strong) FontWeight.SemiBold else FontWeight.Normal,
            color = color,
        )
    }
}

/** «Записать трату»: на что, сколько, статья и когда — как «💸 Трата» в боте. */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun ExpenseScreen(vm: MainViewModel, nav: Navigator) {
    val context = LocalContext.current
    val p = LocalPalette.current
    val now by vm.now.collectAsStateWithLifecycle()
    val today = now.atZone(AppTime.ZONE).toLocalDate()
    var title by rememberSaveable { mutableStateOf("") }
    var amountText by rememberSaveable { mutableStateOf("") }
    var currency by rememberSaveable { mutableStateOf("RUB") }
    var category by rememberSaveable { mutableStateOf("other") }
    var day by rememberSaveable { mutableLongStateOf(today.toEpochDay()) }
    val amount = MoneyRules.parse(amountText)
    val amountBad = amountText.isNotBlank() && amount == null
    val canSave = title.isNotBlank() && amount != null
    val chosen = LocalDate.ofEpochDay(day)

    fun save() {
        val parsed = amount ?: return
        val spentAt = if (chosen == today) Instant.now() else chosen.atTime(LocalTime.NOON).atZone(AppTime.ZONE).toInstant()
        vm.recordExpense(title, Money(parsed.first, currency, category), spentAt) { nav.back() }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.expense_title)) },
                navigationIcon = {
                    IconButton(onClick = { nav.back() }) {
                        Icon(Icons.Filled.Close, contentDescription = stringResource(R.string.cancel))
                    }
                },
                actions = {
                    TextButton(onClick = { save() }, enabled = canSave) { Text(stringResource(R.string.expense_save)) }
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
                label = { Text(stringResource(R.string.expense_what)) },
                singleLine = true,
                keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
                modifier = Modifier.fillMaxWidth(),
            )
            Spacer(Modifier.height(12.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = amountText,
                    onValueChange = { text ->
                        amountText = text.take(30)
                        val parsed = MoneyRules.parse(text)
                        if (parsed != null && Regex("[$€]|usd|eur|долл|евро", RegexOption.IGNORE_CASE).containsMatchIn(text)) {
                            currency = parsed.second
                        }
                    },
                    label = { Text(stringResource(R.string.expense_amount)) },
                    isError = amountBad,
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                    modifier = Modifier.weight(1f),
                )
                for (c in MoneyRules.CURRENCIES) {
                    Chip(MoneyRules.sign(c), selected = currency == c, onClick = { currency = c })
                }
            }
            if (amountBad) {
                Spacer(Modifier.height(6.dp))
                Text(stringResource(R.string.amount_bad), style = MaterialTheme.typography.bodySmall, color = p.burning)
            }
            Spacer(Modifier.height(18.dp))
            Text(stringResource(R.string.field_spend_category), style = MaterialTheme.typography.titleSmall, color = p.ink2)
            Spacer(Modifier.height(8.dp))
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                for (code in MoneyRules.CATEGORIES) {
                    Chip(
                        "${MoneyRules.EMOJI[code].orEmpty()} ${Format.spend(context, code)}",
                        selected = category == code,
                        onClick = { category = code },
                    )
                }
            }
            Spacer(Modifier.height(18.dp))
            Text(stringResource(R.string.expense_when), style = MaterialTheme.typography.titleSmall, color = p.ink2)
            Spacer(Modifier.height(8.dp))
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Chip(stringResource(R.string.day_today), selected = chosen == today, onClick = { day = today.toEpochDay() })
                val yesterday = today.minusDays(1)
                Chip(stringResource(R.string.day_yesterday), selected = chosen == yesterday, onClick = { day = yesterday.toEpochDay() })
                val other = chosen.isBefore(yesterday)
                Chip(
                    if (other) Format.longDate(context, chosen) else stringResource(R.string.expense_other_day),
                    selected = other,
                    onClick = {
                        pickDateTime(context, chosen.atTime(LocalTime.NOON).atZone(AppTime.ZONE).toInstant()) { picked ->
                            val d = picked.atZone(AppTime.ZONE).toLocalDate()
                            day = (if (d.isAfter(today)) today else d).toEpochDay()
                        }
                    },
                )
            }
        }
    }
}
