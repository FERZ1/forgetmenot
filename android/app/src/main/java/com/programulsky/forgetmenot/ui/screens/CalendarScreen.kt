package com.programulsky.forgetmenot.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Add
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
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.programulsky.forgetmenot.R
import com.programulsky.forgetmenot.domain.CalendarDays
import com.programulsky.forgetmenot.domain.CalendarEntry
import com.programulsky.forgetmenot.domain.CalendarView
import com.programulsky.forgetmenot.domain.Item
import com.programulsky.forgetmenot.domain.Lists
import com.programulsky.forgetmenot.domain.UrgencyScale
import com.programulsky.forgetmenot.sync.SyncStatus
import com.programulsky.forgetmenot.ui.Format
import com.programulsky.forgetmenot.ui.MainViewModel
import com.programulsky.forgetmenot.ui.Navigator
import com.programulsky.forgetmenot.ui.components.ItemRow
import com.programulsky.forgetmenot.ui.components.MainNavBar
import com.programulsky.forgetmenot.ui.components.SectionHeader
import com.programulsky.forgetmenot.ui.components.Segmented
import com.programulsky.forgetmenot.ui.components.SyncIndicator
import com.programulsky.forgetmenot.ui.components.Tab
import com.programulsky.forgetmenot.ui.components.showUndo
import com.programulsky.forgetmenot.ui.theme.LocalPalette
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.YearMonth
import kotlin.math.roundToInt
import kotlinx.coroutines.launch

/**
 * Календарь (этап 5): месяц, неделя и день — тот же экран, что у компьютера
 * (windows/src/panel/screens/Calendar.tsx). Точка на дне — задача, её цвет —
 * срочность; кольцо — будущий раз повторяющейся задачи.
 *
 * Срок переносится перетаскиванием: задачу в списке удерживают и ведут на день
 * в сетке — время суток остаётся прежним. У повторяющейся задачи переносится
 * только этот раз, расписание идёт дальше как было.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CalendarScreen(vm: MainViewModel, nav: Navigator) {
    val items by vm.items.collectAsStateWithLifecycle()
    val now by vm.now.collectAsStateWithLifecycle()
    val syncStatus by vm.syncStatus.collectAsStateWithLifecycle()
    val unsent by vm.unsent.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val snackbar = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    val today = Lists.localDate(now)

    // Вид и выбранный день переживают уход на карточку и обратно.
    var viewName by rememberSaveable { mutableStateOf(CalendarView.MONTH.name) }
    val view = CalendarView.valueOf(viewName)
    var selectedDay by rememberSaveable { mutableLongStateOf(today.toEpochDay()) }
    val selected = LocalDate.ofEpochDay(selectedDay)

    // Месяц — сеткой целых недель; неделя и день — полосой недели над списком.
    val (from, to) = if (view == CalendarView.MONTH) CalendarDays.monthGrid(selected) else CalendarDays.weekOf(selected)
    val all = items.orEmpty()
    val byDay = remember(all, from, to) { CalendarDays.byDay(all, from, to) }
    val drag = remember { CalendarDrag() }
    SideEffect { drag.firstDay = from }

    val undo = stringResource(R.string.undo)
    val moveTo: (Item, LocalDate) -> Unit = { item, day ->
        val deadline = item.deadlineAt
        if (deadline != null) {
            val next = CalendarDays.moveToDay(deadline, day)
            if (next != deadline) {
                vm.setDeadline(item.id, next)
                val message = context.getString(R.string.snack_postponed, Format.deadline(context, next, Instant.now()))
                scope.launch { snackbar.showUndo(message, undo) { vm.put(item) } }
            }
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.calendar)) },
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
        bottomBar = { MainNavBar(Tab.CALENDAR, nav) },
        floatingActionButton = {
            // Новая запись — на выбранный день (если он не в прошлом).
            FloatingActionButton(onClick = { nav.create(day = selected.takeIf { !it.isBefore(today) }) }) {
                Icon(Icons.Filled.Add, contentDescription = stringResource(R.string.create))
            }
        },
        snackbarHost = { SnackbarHost(snackbar) },
    ) { padding ->
        Box(
            Modifier
                .padding(padding)
                .fillMaxSize()
                .onGloballyPositioned { drag.origin = it.positionInRoot() },
        ) {
            Column(Modifier.fillMaxSize()) {
                CalendarHeader(
                    view = view,
                    selected = selected,
                    today = today,
                    count = if (view == CalendarView.MONTH) CalendarDays.monthCount(byDay, selected) else 0,
                    onShift = { delta -> selectedDay = CalendarDays.shift(view, selected, delta).toEpochDay() },
                    onToday = { selectedDay = today.toEpochDay() },
                )
                Segmented(
                    options = listOf(
                        stringResource(R.string.calendar_day),
                        stringResource(R.string.calendar_week),
                        stringResource(R.string.calendar_month),
                    ),
                    selected = view.ordinal,
                    onSelect = { viewName = CalendarView.entries[it].name },
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp).fillMaxWidth(),
                )
                val openDay: (LocalDate) -> Unit = { day ->
                    selectedDay = day.toEpochDay()
                    viewName = CalendarView.DAY.name
                }
                when (view) {
                    CalendarView.MONTH -> {
                        MonthGrid(
                            from = from,
                            to = to,
                            selected = selected,
                            today = today,
                            now = now,
                            byDay = byDay,
                            drag = drag,
                            onPick = { day -> selectedDay = day.toEpochDay() },
                        )
                        DayList(
                            day = selected,
                            today = today,
                            now = now,
                            entries = byDay[selected].orEmpty(),
                            showTitle = true,
                            drag = drag,
                            nav = nav,
                            onMove = moveTo,
                            modifier = Modifier.weight(1f),
                        )
                    }
                    CalendarView.WEEK -> {
                        WeekStrip(from, selected, today, now, byDay, drag, onPick = openDay)
                        WeekList(
                            monday = from,
                            today = today,
                            now = now,
                            byDay = byDay,
                            drag = drag,
                            nav = nav,
                            onMove = moveTo,
                            onDay = openDay,
                            modifier = Modifier.weight(1f),
                        )
                    }
                    CalendarView.DAY -> {
                        WeekStrip(from, selected, today, now, byDay, drag, onPick = { day -> selectedDay = day.toEpochDay() })
                        DayList(
                            day = selected,
                            today = today,
                            now = now,
                            entries = byDay[selected].orEmpty(),
                            showTitle = false,
                            drag = drag,
                            nav = nav,
                            onMove = moveTo,
                            modifier = Modifier.weight(1f),
                        )
                    }
                }
            }
            DragGhost(drag)
        }
    }
}

/**
 * Перетаскивание задачи на другой день. Цели — ячейки сетки или полосы недели
 * по их месту ([targets]: номер ячейки → её положение на экране); день ячейки —
 * [firstDay] плюс номер. Палец — в координатах окна.
 */
@Stable
private class CalendarDrag {
    var item by mutableStateOf<Item?>(null)
        private set
    var pointer by mutableStateOf(Offset.Zero)
        private set
    var overSlot by mutableStateOf<Int?>(null)
        private set

    /** Где на экране начинается календарь — от этого места рисуется «призрак» задачи. */
    var origin: Offset = Offset.Zero
    var firstDay: LocalDate = LocalDate.of(1970, 1, 1)
    val targets = HashMap<Int, LayoutCoordinates>()

    fun start(dragged: Item, at: Offset) {
        item = dragged
        pointer = at
        overSlot = hit(at)
    }

    fun moveBy(delta: Offset) {
        pointer += delta
        overSlot = hit(pointer)
    }

    /** Отпустили: задача и день, над которым отпустили, — или ничего, если не над днём. */
    fun finish(): Pair<Item, LocalDate>? {
        val dragged = item
        val slot = overSlot
        cancel()
        return if (dragged != null && slot != null) dragged to firstDay.plusDays(slot.toLong()) else null
    }

    fun cancel() {
        item = null
        overSlot = null
    }

    private fun hit(at: Offset): Int? =
        targets.entries.firstOrNull { (_, coords) -> coords.isAttached && coords.boundsInRoot().contains(at) }?.key
}

/** Положение строки на экране — для пересчёта касания в координаты окна. */
private class CoordsHolder {
    var coords: LayoutCoordinates? = null
}

@Composable
private fun CalendarHeader(
    view: CalendarView,
    selected: LocalDate,
    today: LocalDate,
    count: Int,
    onShift: (Long) -> Unit,
    onToday: () -> Unit,
) {
    val context = LocalContext.current
    val p = LocalPalette.current
    val title = when (view) {
        CalendarView.MONTH -> Format.monthTitle(context, YearMonth.from(selected))
        CalendarView.WEEK -> Format.weekTitle(context, CalendarDays.mondayOf(selected))
        CalendarView.DAY -> Format.dayTitle(context, selected, today)
    }
    val labels = when (view) {
        CalendarView.MONTH -> R.string.month_previous to R.string.month_next
        CalendarView.WEEK -> R.string.week_previous to R.string.week_next
        CalendarView.DAY -> R.string.day_previous to R.string.day_next
    }
    val showsToday = when (view) {
        CalendarView.WEEK -> CalendarDays.mondayOf(selected) == CalendarDays.mondayOf(today)
        else -> selected == today
    }
    Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        IconButton(onClick = { onShift(-1) }) {
            Icon(Icons.AutoMirrored.Filled.KeyboardArrowLeft, contentDescription = stringResource(labels.first))
        }
        Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
            Text(title, style = MaterialTheme.typography.titleMedium, color = p.ink, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (count > 0) {
                Text(
                    context.resources.getQuantityString(R.plurals.calendar_tasks, count, count),
                    style = MaterialTheme.typography.bodySmall,
                    color = p.ink3,
                )
            }
        }
        IconButton(onClick = { onShift(1) }) {
            Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = stringResource(labels.second))
        }
        if (!showsToday) {
            TextButton(onClick = onToday) { Text(stringResource(R.string.calendar_today)) }
        }
    }
}

@Composable
private fun WeekdayNames() {
    val context = LocalContext.current
    val p = LocalPalette.current
    val names = remember(context) { Format.weekdayShort(context) }
    Row(Modifier.fillMaxWidth().padding(bottom = 2.dp)) {
        names.forEachIndexed { index, name ->
            Text(
                name,
                modifier = Modifier.weight(1f),
                textAlign = TextAlign.Center,
                style = MaterialTheme.typography.labelSmall,
                // Суббота и воскресенье — чуть заметнее (0.10.0).
                color = if (index >= 5) p.ink2 else p.ink3,
            )
        }
    }
}

@Composable
private fun MonthGrid(
    from: LocalDate,
    to: LocalDate,
    selected: LocalDate,
    today: LocalDate,
    now: Instant,
    byDay: Map<LocalDate, List<CalendarEntry>>,
    drag: CalendarDrag,
    onPick: (LocalDate) -> Unit,
) {
    val month = YearMonth.from(selected)
    val weeks = ((to.toEpochDay() - from.toEpochDay() + 1) / 7).toInt()
    Column(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp)) {
        WeekdayNames()
        for (week in 0 until weeks) {
            Row(Modifier.fillMaxWidth()) {
                for (weekday in 0 until 7) {
                    val slot = week * 7 + weekday
                    val day = from.plusDays(slot.toLong())
                    DayCell(
                        slot = slot,
                        day = day,
                        inMonth = YearMonth.from(day) == month,
                        selected = day == selected,
                        today = day == today,
                        entries = byDay[day].orEmpty(),
                        now = now,
                        drag = drag,
                        onClick = { onPick(day) },
                        modifier = Modifier.weight(1f),
                    )
                }
            }
        }
    }
}

/** Неделя одной строкой — над списком недели и дня; на её дни переносят задачи. */
@Composable
private fun WeekStrip(
    monday: LocalDate,
    selected: LocalDate,
    today: LocalDate,
    now: Instant,
    byDay: Map<LocalDate, List<CalendarEntry>>,
    drag: CalendarDrag,
    onPick: (LocalDate) -> Unit,
) {
    Column(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp)) {
        WeekdayNames()
        Row(Modifier.fillMaxWidth()) {
            for (weekday in 0 until 7) {
                val day = monday.plusDays(weekday.toLong())
                DayCell(
                    slot = weekday,
                    day = day,
                    inMonth = true,
                    selected = day == selected,
                    today = day == today,
                    entries = byDay[day].orEmpty(),
                    now = now,
                    drag = drag,
                    onClick = { onPick(day) },
                    modifier = Modifier.weight(1f),
                )
            }
        }
    }
}

@Composable
private fun DayCell(
    slot: Int,
    day: LocalDate,
    inMonth: Boolean,
    selected: Boolean,
    today: Boolean,
    entries: List<CalendarEntry>,
    now: Instant,
    drag: CalendarDrag,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val p = LocalPalette.current
    val onAccent = MaterialTheme.colorScheme.onPrimary
    val over = drag.item != null && drag.overSlot == slot
    val shape = RoundedCornerShape(10.dp)
    // Ячейка ушла с экрана — с ней уходит и цель для перетаскивания.
    DisposableEffect(drag, slot) {
        onDispose { drag.targets.remove(slot) }
    }
    // 0.10.0: сегодня — кружком вокруг числа, выбранный день — мягким акцентом,
    // выходные — оттенком.
    val weekend = day.dayOfWeek == DayOfWeek.SATURDAY || day.dayOfWeek == DayOfWeek.SUNDAY
    val background = when {
        selected || over -> p.accentSoft
        weekend -> p.surface2.copy(alpha = 0.6f)
        else -> Color.Transparent
    }
    Column(
        modifier
            .height(56.dp)
            .padding(2.dp)
            .alpha(if (inMonth) 1f else 0.45f)
            .clip(shape)
            .background(background)
            .then(if (over) Modifier.border(2.dp, p.accent, shape) else Modifier)
            .onGloballyPositioned { drag.targets[slot] = it }
            .clickable(onClick = onClick),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Box(
            Modifier
                .size(26.dp)
                .clip(CircleShape)
                .background(if (today) p.accent else Color.Transparent),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                day.dayOfMonth.toString(),
                style = MaterialTheme.typography.bodyMedium,
                color = if (today) onAccent else p.ink,
                fontWeight = if (today || selected) FontWeight.SemiBold else FontWeight.Normal,
            )
        }
        Spacer(Modifier.height(2.dp))
        // Точки крупнее с 0.8.0: их видно без лупы. «+2» — сколько ещё не поместилось.
        Row(
            Modifier.height(10.dp),
            horizontalArrangement = Arrangement.spacedBy(3.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            for (entry in entries.take(3)) {
                val color = when {
                    entry.future -> p.calm
                    else -> p.urgency(UrgencyScale.of(entry.item, now))
                }
                val dot = Modifier.size(8.dp).clip(CircleShape)
                // Кольцо — будущий раз повторяющейся задачи, точка — срок.
                Box(if (entry.future) dot.border(2.dp, color, CircleShape) else dot.background(color))
            }
            if (entries.size > 3) {
                Text(
                    "+${entries.size - 3}",
                    fontSize = 10.sp,
                    lineHeight = 10.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = p.ink2,
                )
            }
        }
    }
}

@Composable
private fun DayList(
    day: LocalDate,
    today: LocalDate,
    now: Instant,
    entries: List<CalendarEntry>,
    showTitle: Boolean,
    drag: CalendarDrag,
    nav: Navigator,
    onMove: (Item, LocalDate) -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    LazyColumn(modifier.fillMaxWidth(), contentPadding = PaddingValues(bottom = 96.dp)) {
        if (showTitle) {
            item(key = "title") { SectionHeader(Format.dayTitle(context, day, today)) }
        }
        if (entries.isEmpty()) {
            item(key = "empty") { CalendarHint(context.getString(R.string.calendar_empty_day)) }
        }
        items(entries, key = { "${it.item.id}:${it.at.toEpochMilli()}" }) { entry ->
            EntryRow(entry, now, drag, onOpen = { nav.open(entry.item.id) }, onMove = onMove)
        }
        if (entries.any { !it.future }) {
            item(key = "hint-drag") { CalendarHint(context.getString(R.string.calendar_drag_hint)) }
        }
        if (entries.any { it.future }) {
            item(key = "hint-repeat") { CalendarHint(context.getString(R.string.calendar_repeat_hint)) }
        }
    }
}

@Composable
private fun WeekList(
    monday: LocalDate,
    today: LocalDate,
    now: Instant,
    byDay: Map<LocalDate, List<CalendarEntry>>,
    drag: CalendarDrag,
    nav: Navigator,
    onMove: (Item, LocalDate) -> Unit,
    onDay: (LocalDate) -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val p = LocalPalette.current
    LazyColumn(modifier.fillMaxWidth(), contentPadding = PaddingValues(bottom = 96.dp)) {
        for (offset in 0L until 7L) {
            val day = monday.plusDays(offset)
            val entries = byDay[day].orEmpty()
            item(key = "h-$day") {
                // Заголовок дня — переход к этому дню.
                Row(
                    Modifier
                        .fillMaxWidth()
                        .clickable { onDay(day) }
                        .padding(start = 20.dp, end = 20.dp, top = 16.dp, bottom = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        Format.dayTitle(context, day, today),
                        style = MaterialTheme.typography.titleSmall,
                        color = if (day == today) p.accent else p.ink2,
                        fontWeight = FontWeight.SemiBold,
                    )
                    if (entries.isNotEmpty()) {
                        Spacer(Modifier.width(8.dp))
                        Text(entries.size.toString(), style = MaterialTheme.typography.titleSmall, color = p.ink3)
                    }
                }
            }
            items(entries, key = { "$day:${it.item.id}:${it.at.toEpochMilli()}" }) { entry ->
                EntryRow(entry, now, drag, onOpen = { nav.open(entry.item.id) }, onMove = onMove)
            }
        }
        item(key = "hint-drag") { CalendarHint(context.getString(R.string.calendar_drag_hint)) }
    }
}

/**
 * Строка календаря. Срок задачи можно удержать и перетащить на день в сетке;
 * будущий раз повторяющейся задачи — не срок, его не переносят.
 */
@Composable
private fun EntryRow(
    entry: CalendarEntry,
    now: Instant,
    drag: CalendarDrag,
    onOpen: () -> Unit,
    onMove: (Item, LocalDate) -> Unit,
) {
    if (entry.future) {
        FutureRow(entry, onOpen)
        return
    }
    val haptic = LocalHapticFeedback.current
    val holder = remember { CoordsHolder() }
    val current by rememberUpdatedState(entry.item)
    val move by rememberUpdatedState(onMove)
    ItemRow(
        entry.item,
        now,
        onClick = onOpen,
        modifier = Modifier
            .onGloballyPositioned { holder.coords = it }
            .pointerInput(drag) {
                detectDragGesturesAfterLongPress(
                    onDragStart = { offset ->
                        val coords = holder.coords
                        if (coords != null && coords.isAttached) {
                            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                            drag.start(current, coords.localToRoot(offset))
                        }
                    },
                    onDrag = { change, amount ->
                        change.consume()
                        drag.moveBy(amount)
                    },
                    onDragEnd = {
                        val dropped = drag.finish()
                        if (dropped != null) move(dropped.first, dropped.second)
                    },
                    onDragCancel = { drag.cancel() },
                )
            },
    )
}

/** Будущий раз повторяющейся задачи: без действий; нажатие — карточка самой задачи. */
@Composable
private fun FutureRow(entry: CalendarEntry, onOpen: () -> Unit) {
    val p = LocalPalette.current
    Row(
        Modifier
            .fillMaxWidth()
            .height(IntrinsicSize.Min)
            .background(p.surface)
            .clickable(onClick = onOpen),
    ) {
        Box(Modifier.width(4.dp).fillMaxHeight().background(p.calm.copy(alpha = 0.45f)))
        Column(Modifier.weight(1f).padding(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 12.dp)) {
            Text(
                entry.item.title,
                style = MaterialTheme.typography.bodyLarge,
                color = p.ink2,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            Row(Modifier.padding(top = 4.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(Format.time(entry.at), style = MaterialTheme.typography.bodyMedium, color = p.ink3)
                Text("↻ " + stringResource(R.string.repeat_mark), style = MaterialTheme.typography.bodyMedium, color = p.ink3)
            }
        }
    }
}

@Composable
private fun CalendarHint(text: String) {
    val p = LocalPalette.current
    Text(
        text,
        style = MaterialTheme.typography.bodySmall,
        color = p.ink2,
        modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 12.dp),
    )
}

/** «Призрак» перетаскиваемой задачи — над пальцем, чтобы палец его не закрывал. */
@Composable
private fun DragGhost(drag: CalendarDrag) {
    val item = drag.item ?: return
    val p = LocalPalette.current
    val shape = RoundedCornerShape(10.dp)
    Text(
        item.title,
        style = MaterialTheme.typography.bodyMedium,
        color = p.ink,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        modifier = Modifier
            .offset {
                IntOffset(
                    (drag.pointer.x - drag.origin.x).roundToInt() - 24.dp.roundToPx(),
                    (drag.pointer.y - drag.origin.y).roundToInt() - 64.dp.roundToPx(),
                )
            }
            .widthIn(max = 260.dp)
            .shadow(6.dp, shape)
            .background(p.surface, shape)
            .border(1.dp, p.accent, shape)
            .padding(horizontal = 12.dp, vertical = 8.dp),
    )
}
