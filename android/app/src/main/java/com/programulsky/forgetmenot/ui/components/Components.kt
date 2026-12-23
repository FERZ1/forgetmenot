package com.programulsky.forgetmenot.ui.components

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.DateRange
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.SwipeToDismissBox
import androidx.compose.material3.SwipeToDismissBoxValue
import androidx.compose.material3.Text
import androidx.compose.material3.rememberSwipeToDismissBoxState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.programulsky.forgetmenot.R
import com.programulsky.forgetmenot.domain.Item
import com.programulsky.forgetmenot.domain.Lists
import com.programulsky.forgetmenot.domain.MoneyRules
import com.programulsky.forgetmenot.domain.Priority
import com.programulsky.forgetmenot.domain.Status
import com.programulsky.forgetmenot.domain.Urgency
import com.programulsky.forgetmenot.domain.UrgencyScale
import com.programulsky.forgetmenot.ui.Format
import com.programulsky.forgetmenot.ui.theme.LocalPalette
import java.time.Instant
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Что можно сделать со строкой списка. Закрепить, изменить и в корзину (0.10.0) —
 * в меню по долгому нажатию; нет действия — нет и пункта.
 */
class RowActions(
    val open: (Item) -> Unit,
    val done: (Item) -> Unit,
    val postpone: (Item) -> Unit,
    val pin: ((Item) -> Unit)? = null,
    val edit: ((Item) -> Unit)? = null,
    val trash: ((Item) -> Unit)? = null,
)

@Composable
fun SectionHeader(title: String, count: Int? = null, modifier: Modifier = Modifier) {
    val p = LocalPalette.current
    Row(
        modifier.fillMaxWidth().padding(start = 20.dp, end = 20.dp, top = 18.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(title, style = MaterialTheme.typography.titleSmall, color = p.ink2, fontWeight = FontWeight.SemiBold)
        if (count != null) {
            Spacer(Modifier.width(8.dp))
            Text(count.toString(), style = MaterialTheme.typography.titleSmall, color = p.ink3)
        }
    }
}

/**
 * Строка записи (0.10.0): полоса срочности и кружок «выполнить» слева, в первой
 * строке — заголовок и срок справа, во второй — сумма, приоритет, статус,
 * категории и прогресс чек-листа. Закреплённая — со значком перед заголовком.
 */
@OptIn(ExperimentalLayoutApi::class, ExperimentalFoundationApi::class)
@Composable
fun ItemRow(
    item: Item,
    now: Instant,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    onDone: (() -> Unit)? = null,
    onLongClick: (() -> Unit)? = null,
) {
    val p = LocalPalette.current
    val context = LocalContext.current
    val urgency = UrgencyScale.of(item, now)
    Row(
        modifier
            .fillMaxWidth()
            .height(IntrinsicSize.Min)
            .background(p.surface)
            .combinedClickable(onClick = onClick, onLongClick = onLongClick),
    ) {
        Box(
            Modifier
                .width(4.dp)
                .fillMaxHeight()
                .background(if (item.isOpen) p.urgency(urgency) else Color.Transparent),
        )
        DoneCircle(item, onDone)
        Column(Modifier.weight(1f).padding(start = 2.dp, end = 16.dp, top = 12.dp, bottom = 12.dp)) {
            val deadline = item.deadlineAt
            Row(verticalAlignment = Alignment.Top) {
                if (item.isOpen && item.pinned) {
                    Icon(
                        FmnIcons.Pin,
                        contentDescription = stringResource(R.string.pinned_mark),
                        tint = p.accent,
                        modifier = Modifier.padding(top = 3.dp, end = 5.dp).size(14.dp),
                    )
                }
                Text(
                    item.title,
                    style = MaterialTheme.typography.bodyLarge,
                    color = if (item.isOpen) p.ink else p.ink3,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                if (item.isOpen && deadline != null) {
                    Text(
                        Format.deadline(context, deadline, now),
                        style = MaterialTheme.typography.bodyMedium,
                        color = if (urgency == Urgency.OVERDUE) p.overdue else p.ink2,
                        fontWeight = if (urgency == Urgency.OVERDUE) FontWeight.SemiBold else FontWeight.Normal,
                        maxLines = 1,
                        modifier = Modifier.padding(start = 10.dp, top = 2.dp),
                    )
                }
            }
            val status = Lists.effectiveStatus(item, now)
            val showStatus = item.isOpen && item.status == Status.ACTIVE
            val marks = item.isOpen && hasContentMarks(item)
            val money = item.money
            val spent = money != null && item.status == Status.DONE
            if (item.priority != Priority.NORMAL || showStatus || marks || money != null || (!item.isOpen && deadline != null)) {
                FlowRow(
                    Modifier.padding(top = 4.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    if (spent) {
                        // Трата: когда потрачено.
                        Text(
                            context.getString(R.string.card_spent_on, Format.deadline(context, item.completedAt ?: item.updatedAt, now)),
                            style = MaterialTheme.typography.bodyMedium,
                            color = p.ink2,
                        )
                    } else if (!item.isOpen && deadline != null) {
                        Text(Format.deadline(context, deadline, now), style = MaterialTheme.typography.bodyMedium, color = p.ink3)
                    }
                    if (money != null) {
                        Text(
                            MoneyRules.format(money),
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = FontWeight.SemiBold,
                            color = p.ink,
                        )
                    }
                    PriorityLabel(item.priority)
                    if (showStatus) {
                        Text(Format.status(context, status), style = MaterialTheme.typography.bodyMedium, color = p.accent)
                    }
                    if (marks) ContentMarks(item)
                }
            }
        }
    }
}

/** Кружок «выполнить» слева в строке; у закрытой записи — отмеченный, у сервера без оплаты — место. */
@Composable
private fun DoneCircle(item: Item, onDone: (() -> Unit)?) {
    val p = LocalPalette.current
    val label = stringResource(if (item.money != null) R.string.action_paid else R.string.mark_done)
    val done = !item.isOpen && item.status == Status.DONE && item.deletedAt == null
    Box(Modifier.padding(start = 12.dp, end = 10.dp, top = 12.dp).size(24.dp), contentAlignment = Alignment.Center) {
        when {
            item.isOpen && onDone != null -> Box(
                Modifier
                    .size(22.dp)
                    .clip(CircleShape)
                    .border(1.6.dp, p.ink3, CircleShape)
                    .clickable(onClickLabel = label, onClick = onDone),
            )
            done -> Box(Modifier.size(22.dp).clip(CircleShape).background(p.ok), contentAlignment = Alignment.Center) {
                Icon(Icons.Filled.Check, contentDescription = null, tint = Color.White, modifier = Modifier.size(15.dp))
            }
            else -> Unit
        }
    }
}

@Composable
fun PriorityLabel(priority: Priority) {
    if (priority == Priority.NORMAL) return
    val p = LocalPalette.current
    val color = when (priority) {
        Priority.CRITICAL -> p.burning
        Priority.HIGH -> p.pressing
        else -> p.ink3
    }
    Text(Format.priority(LocalContext.current, priority), style = MaterialTheme.typography.bodyMedium, color = color)
}

/**
 * Смахивание: вправо — выполнить, влево — отложить. Само действие выполняет
 * вызывающий и показывает «Отменить» на пять секунд — случайный жест ничего не стоит.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SwipeRow(
    onSwipeRight: (() -> Unit)?,
    onSwipeLeft: (() -> Unit)?,
    content: @Composable () -> Unit,
) {
    val p = LocalPalette.current
    val right by rememberUpdatedState(onSwipeRight)
    val left by rememberUpdatedState(onSwipeLeft)
    val state = rememberSwipeToDismissBoxState()

    LaunchedEffect(state.currentValue) {
        when (state.currentValue) {
            SwipeToDismissBoxValue.StartToEnd -> {
                right?.invoke()
                state.snapTo(SwipeToDismissBoxValue.Settled)
            }
            SwipeToDismissBoxValue.EndToStart -> {
                left?.invoke()
                state.snapTo(SwipeToDismissBoxValue.Settled)
            }
            SwipeToDismissBoxValue.Settled -> Unit
        }
    }

    SwipeToDismissBox(
        state = state,
        enableDismissFromStartToEnd = onSwipeRight != null,
        enableDismissFromEndToStart = onSwipeLeft != null,
        backgroundContent = {
            val direction = state.dismissDirection
            val toRight = direction == SwipeToDismissBoxValue.StartToEnd
            val color = when (direction) {
                SwipeToDismissBoxValue.StartToEnd -> p.ok
                SwipeToDismissBoxValue.EndToStart -> p.soon
                SwipeToDismissBoxValue.Settled -> Color.Transparent
            }
            Box(
                Modifier.fillMaxSize().background(color).padding(horizontal = 24.dp),
                contentAlignment = if (toRight) Alignment.CenterStart else Alignment.CenterEnd,
            ) {
                if (direction != SwipeToDismissBoxValue.Settled) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            if (toRight) Icons.Filled.Check else Icons.Filled.DateRange,
                            contentDescription = null,
                            tint = Color.White,
                        )
                        Spacer(Modifier.width(8.dp))
                        Text(
                            stringResource(if (toRight) R.string.swipe_done else R.string.swipe_postpone),
                            color = Color.White,
                            style = MaterialTheme.typography.labelLarge,
                        )
                    }
                }
            }
        },
    ) {
        content()
    }
}

@Composable
fun TaskRow(item: Item, now: Instant, actions: RowActions) {
    val postpone: (() -> Unit)? = if (item.deadlineAt != null) {
        { actions.postpone(item) }
    } else {
        null
    }
    // Сервер без оплаты — не задача: «Готово» у него нет, его отключают в карточке.
    val done: (() -> Unit)? = if (item.server != null && item.money == null) {
        null
    } else {
        { actions.done(item) }
    }
    var menu by remember { mutableStateOf(false) }
    SwipeRow(onSwipeRight = done, onSwipeLeft = postpone) {
        Box {
            ItemRow(item, now, onClick = { actions.open(item) }, onDone = done, onLongClick = if (item.isOpen) ({ menu = true }) else null)
            RowMenu(item, now, actions, expanded = menu, done = done, postpone = postpone) { menu = false }
        }
    }
}

/** Меню строки по долгому нажатию (0.10.0): открыть, изменить, на завтра, закрепить, выполнить, в корзину. */
@Composable
private fun RowMenu(
    item: Item,
    now: Instant,
    actions: RowActions,
    expanded: Boolean,
    done: (() -> Unit)?,
    postpone: (() -> Unit)?,
    onDismiss: () -> Unit,
) {
    DropdownMenu(expanded = expanded, onDismissRequest = onDismiss) {
        fun pick(action: () -> Unit) {
            onDismiss()
            action()
        }
        DropdownMenuItem(text = { Text(stringResource(R.string.action_open)) }, onClick = { pick { actions.open(item) } })
        actions.edit?.let { edit ->
            DropdownMenuItem(text = { Text(stringResource(R.string.action_edit)) }, onClick = { pick { edit(item) } })
        }
        val deadline = item.deadlineAt
        if (postpone != null && deadline != null) {
            val tomorrow = !Lists.localDate(deadline).isAfter(Lists.localDate(now))
            DropdownMenuItem(
                text = { Text(stringResource(if (tomorrow) R.string.action_tomorrow else R.string.action_day_later)) },
                onClick = { pick(postpone) },
            )
        }
        actions.pin?.let { pin ->
            DropdownMenuItem(
                text = { Text(stringResource(if (item.pinned) R.string.item_unpin else R.string.item_pin)) },
                onClick = { pick { pin(item) } },
            )
        }
        if (done != null) {
            DropdownMenuItem(
                text = { Text(stringResource(if (item.money != null) R.string.action_paid else R.string.mark_done)) },
                onClick = { pick(done) },
            )
        }
        actions.trash?.let { trash ->
            DropdownMenuItem(
                text = { Text(stringResource(R.string.action_trash), color = LocalPalette.current.burning) },
                onClick = { pick { trash(item) } },
            )
        }
    }
}

/** Переключатель «Сегодня | 7 дней | Все». */
@Composable
fun Segmented(options: List<String>, selected: Int, onSelect: (Int) -> Unit, modifier: Modifier = Modifier) {
    val p = LocalPalette.current
    Row(
        modifier
            .clip(RoundedCornerShape(12.dp))
            .background(p.surface2)
            .padding(3.dp),
    ) {
        options.forEachIndexed { index, label ->
            val isSelected = index == selected
            Box(
                Modifier
                    .weight(1f)
                    .clip(RoundedCornerShape(9.dp))
                    .background(if (isSelected) p.surface else Color.Transparent)
                    .clickable { onSelect(index) }
                    .padding(vertical = 9.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    label,
                    style = MaterialTheme.typography.labelLarge,
                    color = if (isSelected) p.ink else p.ink2,
                )
            }
        }
    }
}

/** Выбираемая метка: варианты срока, приоритета, напоминаний. */
@Composable
fun Chip(label: String, selected: Boolean, onClick: () -> Unit, modifier: Modifier = Modifier) {
    val p = LocalPalette.current
    val shape = RoundedCornerShape(50)
    Box(
        modifier
            .clip(shape)
            .border(1.dp, if (selected) p.accent else p.line, shape)
            .background(if (selected) p.accentSoft else p.surface)
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 8.dp),
    ) {
        Text(label, style = MaterialTheme.typography.labelLarge, color = if (selected) p.accent else p.ink)
    }
}

/** Полоса пройденного времени под сроком — та же доля, что и цвет в списке. */
@Composable
fun ProgressLine(fraction: Float, color: Color, modifier: Modifier = Modifier) {
    val p = LocalPalette.current
    Box(
        modifier
            .fillMaxWidth()
            .height(6.dp)
            .clip(RoundedCornerShape(3.dp))
            .background(p.line),
    ) {
        Box(
            Modifier
                .fillMaxWidth(fraction.coerceIn(0f, 1f))
                .fillMaxHeight()
                .background(color),
        )
    }
}

/** Плашка «напоминания могут не сработать» на главном экране. */
@Composable
fun WarningBanner(text: String, onClick: () -> Unit, modifier: Modifier = Modifier) {
    val p = LocalPalette.current
    Row(
        modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 6.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(p.burning.copy(alpha = 0.12f))
            .clickable(onClick = onClick)
            .padding(14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(Icons.Filled.Warning, contentDescription = null, tint = p.burning)
        Spacer(Modifier.width(12.dp))
        Text(text, style = MaterialTheme.typography.bodyMedium, color = p.ink)
    }
}

/**
 * Подтверждение с «Отменить», которое держится пять секунд. Новое действие
 * сразу убирает прежнее подтверждение: отменить можно последнее.
 */
suspend fun SnackbarHostState.showUndo(message: String, undoLabel: String, onUndo: () -> Unit) {
    currentSnackbarData?.dismiss()
    coroutineScope {
        val timer = launch {
            delay(5_000)
            currentSnackbarData?.dismiss()
        }
        val result = showSnackbar(message, actionLabel = undoLabel, duration = SnackbarDuration.Indefinite)
        timer.cancel()
        if (result == SnackbarResult.ActionPerformed) onUndo()
    }
}
