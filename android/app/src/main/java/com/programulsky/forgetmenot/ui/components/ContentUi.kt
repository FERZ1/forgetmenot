package com.programulsky.forgetmenot.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.ExperimentalTextApi
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.LinkInteractionListener
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withLink
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import com.programulsky.forgetmenot.R
import com.programulsky.forgetmenot.data.AttachProblem
import com.programulsky.forgetmenot.domain.Attachment
import com.programulsky.forgetmenot.domain.Block
import com.programulsky.forgetmenot.domain.Category
import com.programulsky.forgetmenot.domain.ChecklistEntry
import com.programulsky.forgetmenot.domain.ContentRules
import com.programulsky.forgetmenot.domain.Inline
import com.programulsky.forgetmenot.domain.Item
import com.programulsky.forgetmenot.domain.Markdown
import com.programulsky.forgetmenot.domain.Search
import com.programulsky.forgetmenot.sync.FetchProblem
import com.programulsky.forgetmenot.ui.FilesState
import com.programulsky.forgetmenot.ui.Format
import com.programulsky.forgetmenot.ui.theme.LocalPalette

/**
 * Содержимое записи этапа 4 на экранах: категории и теги, чек-лист, вложения,
 * текст с разметкой. Тот же вид, что у компьютера (windows/src/panel/content.tsx).
 */

/** Категории пользователя — для строк списка и карточек (кладутся в AppNav). */
val LocalCategories = compositionLocalOf<List<Category>> { emptyList() }

private val DEFAULT_CATEGORY_COLOR = Color(0xFF2F5FC4)

/** Цвет категории «#RRGGBB». */
fun colorOf(hex: String): Color =
    runCatching { Color(android.graphics.Color.parseColor(hex)) }.getOrDefault(DEFAULT_CATEGORY_COLOR)

fun categoriesOf(item: Item, all: List<Category>): List<Category> {
    val byId = all.associateBy { it.id }
    return item.categoryIds.mapNotNull { byId[it] }
}

@Composable
fun CategoryDot(color: String, size: Dp = 8.dp, modifier: Modifier = Modifier) {
    Box(modifier.size(size).clip(CircleShape).background(colorOf(color)))
}

fun hasContentMarks(item: Item): Boolean =
    item.categoryIds.isNotEmpty() || item.tags.isNotEmpty() || item.checklist.isNotEmpty() || item.attachments.isNotEmpty() ||
        item.repeat != null

/** Метки строки списка: повтор, категории (не больше двух), теги, прогресс чек-листа, вложения. Кладутся в строку меток. */
@Composable
fun ContentMarks(item: Item) {
    val p = LocalPalette.current
    val all = LocalCategories.current
    val cats = remember(item.categoryIds, all) { categoriesOf(item, all) }
    val style = MaterialTheme.typography.bodyMedium
    if (item.repeat != null) Text("↻ " + stringResource(R.string.repeat_mark), style = style, color = p.ink3)
    for (c in cats.take(2)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            CategoryDot(c.color, 7.dp)
            Spacer(Modifier.width(5.dp))
            Text(c.name, style = style, color = p.ink2, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
    if (cats.size > 2) Text("+${cats.size - 2}", style = style, color = p.ink3)
    for (tag in item.tags.take(2)) Text("#$tag", style = style, color = p.ink3, maxLines = 1)
    if (item.checklist.isNotEmpty()) {
        // 0.10.0: «2 из 3» и полоска.
        val (done, total) = ContentRules.progress(item)
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(stringResource(R.string.checklist_of, done, total), style = style, color = p.ink3)
            Spacer(Modifier.width(6.dp))
            Box(Modifier.width(36.dp).height(4.dp).clip(RoundedCornerShape(2.dp)).background(p.line)) {
                Box(
                    Modifier
                        .fillMaxWidth(if (total == 0) 0f else done.toFloat() / total)
                        .fillMaxHeight()
                        .background(if (done == total) p.ok else p.accent),
                )
            }
        }
    }
    if (item.attachments.isNotEmpty()) Text("📎 ${item.attachments.size}", style = style, color = p.ink3)
}

/** Повтор в карточке: правило словами и история последних разов (сделано или пропущено). */
@Composable
fun RepeatBlock(item: Item) {
    val rule = item.repeat ?: return
    if (item.deadlineAt == null) return
    val context = LocalContext.current
    val p = LocalPalette.current
    SectionTitle(stringResource(R.string.field_repeat))
    Text("↻ " + Format.repeatText(context, rule), style = MaterialTheme.typography.bodyLarge, color = p.ink)
    if (item.history.isEmpty()) return
    SectionTitle(stringResource(R.string.history_title))
    for (entry in item.history.asReversed().take(10)) {
        val (day, what) = Format.historyLine(context, entry)
        Row(Modifier.fillMaxWidth().padding(vertical = 3.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(day, style = MaterialTheme.typography.bodyMedium, color = p.ink, modifier = Modifier.weight(1f))
            Text(what, style = MaterialTheme.typography.bodyMedium, color = if (entry.done) p.ok else p.ink3)
        }
    }
}

@Composable
fun SectionTitle(text: String) {
    val p = LocalPalette.current
    Spacer(Modifier.height(20.dp))
    Text(text, style = MaterialTheme.typography.titleSmall, color = p.ink2)
    Spacer(Modifier.height(8.dp))
}

@Composable
private fun Pill(text: String, color: String? = null) {
    val p = LocalPalette.current
    Row(
        Modifier
            .clip(RoundedCornerShape(50))
            .background(p.surface2)
            .padding(horizontal = 12.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (color != null) {
            CategoryDot(color, 8.dp)
            Spacer(Modifier.width(6.dp))
        }
        Text(text, style = MaterialTheme.typography.labelLarge, color = p.ink)
    }
}

/** Категории и теги в карточке. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ContentPills(item: Item) {
    val all = LocalCategories.current
    val cats = remember(item.categoryIds, all) { categoriesOf(item, all) }
    if (cats.isEmpty() && item.tags.isEmpty()) return
    val title = when {
        cats.isEmpty() -> stringResource(R.string.tags)
        item.tags.isEmpty() -> stringResource(R.string.categories)
        else -> stringResource(R.string.categories) + " · " + stringResource(R.string.tags)
    }
    SectionTitle(title)
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        for (c in cats) Pill(c.name, c.color)
        for (tag in item.tags) Pill("#$tag")
    }
}

// ------------------------------------------------------------------ разметка

@OptIn(ExperimentalTextApi::class)
private fun AnnotatedString.Builder.appendInline(nodes: List<Inline>, links: TextLinkStyles, code: SpanStyle, open: (String) -> Unit) {
    for (n in nodes) {
        when (n) {
            is Inline.Text -> append(n.v)
            is Inline.Code -> withStyle(code) { append(n.v) }
            is Inline.Bold -> withStyle(SpanStyle(fontWeight = FontWeight.SemiBold)) { appendInline(n.c, links, code, open) }
            is Inline.Italic -> withStyle(SpanStyle(fontStyle = FontStyle.Italic)) { appendInline(n.c, links, code, open) }
            is Inline.Strike -> withStyle(SpanStyle(textDecoration = TextDecoration.LineThrough)) { appendInline(n.c, links, code, open) }
            is Inline.Link -> {
                val listener = object : LinkInteractionListener {
                    override fun onClick(link: LinkAnnotation) = open(n.url)
                }
                withLink(LinkAnnotation.Url(n.url, links, listener)) { appendInline(n.c, links, code, open) }
            }
        }
    }
}

/** Текст задачи с разметкой. HTML не исполняется: всё рисуется как текст, ссылки — только веб и почта. */
@OptIn(ExperimentalTextApi::class)
@Composable
fun MarkdownText(text: String, modifier: Modifier = Modifier) {
    val p = LocalPalette.current
    val uri = LocalUriHandler.current
    val blocks = remember(text) { Markdown.parseBlocks(text) }
    val links = TextLinkStyles(style = SpanStyle(color = p.accent, textDecoration = TextDecoration.Underline))
    val code = SpanStyle(fontFamily = FontFamily.Monospace, background = p.surface2)
    val open: (String) -> Unit = { url -> runCatching { uri.openUri(url) } }
    fun annotated(lines: List<List<Inline>>): AnnotatedString = buildAnnotatedString {
        lines.forEachIndexed { index, line ->
            if (index > 0) append('\n')
            appendInline(line, links, code, open)
        }
    }

    val body = MaterialTheme.typography.bodyLarge
    Column(modifier, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        for (block in blocks) {
            when (block) {
                is Block.Paragraph -> Text(annotated(block.lines), style = body, color = p.ink)
                is Block.Heading -> Text(
                    annotated(listOf(block.c)),
                    style = when (block.level) {
                        1 -> MaterialTheme.typography.titleLarge
                        2 -> MaterialTheme.typography.titleMedium
                        else -> MaterialTheme.typography.titleSmall
                    },
                    color = p.ink,
                )
                is Block.Bullets -> Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    block.items.forEachIndexed { index, entry ->
                        Row(Modifier.padding(start = (entry.depth * 16).dp)) {
                            val marker = when {
                                entry.task == true -> "☑"
                                entry.task == false -> "☐"
                                block.ordered -> "${block.start + index}."
                                else -> "•"
                            }
                            Text(marker, style = body, color = if (entry.task == true) p.ok else p.ink2)
                            Spacer(Modifier.width(8.dp))
                            Text(annotated(listOf(entry.c)), style = body, color = p.ink)
                        }
                    }
                }
                is Block.Quote -> Row(Modifier.height(IntrinsicSize.Min)) {
                    Box(Modifier.width(3.dp).fillMaxHeight().background(p.line))
                    Spacer(Modifier.width(10.dp))
                    Text(annotated(block.lines), style = body, color = p.ink2)
                }
                is Block.CodeBlock -> Text(
                    block.v,
                    style = MaterialTheme.typography.bodyMedium,
                    fontFamily = FontFamily.Monospace,
                    color = p.ink,
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(10.dp))
                        .background(p.surface2)
                        .padding(12.dp),
                )
                Block.Rule -> HorizontalDivider(color = p.line)
            }
        }
    }
}

// ------------------------------------------------------ перестановка пальцем

/**
 * Столбец, строки которого переставляются перетаскиванием за ручку ([row]
 * получает модификатор ручки). Пока строку тащат, линия показывает, куда она
 * встанет; отпустили — [onMove] получает строку и её новое место (с нуля).
 */
@Composable
fun <T> ReorderableColumn(
    items: List<T>,
    keyOf: (T) -> String,
    enabled: Boolean,
    onMove: (T, Int) -> Unit,
    modifier: Modifier = Modifier,
    row: @Composable (item: T, handle: Modifier) -> Unit,
) {
    val p = LocalPalette.current
    var dragging by remember { mutableStateOf<String?>(null) }
    var offset by remember { mutableFloatStateOf(0f) }
    val heights = remember { mutableStateMapOf<String, Int>() }
    val latestItems by rememberUpdatedState(items)
    val latestOnMove by rememberUpdatedState(onMove)

    /** Куда встанет строка с места [from] при нынешнем сдвиге пальца. */
    fun target(from: Int, list: List<T>): Int {
        var to = from
        var rest = offset
        if (rest > 0) {
            while (to + 1 < list.size) {
                val h = heights[keyOf(list[to + 1])] ?: break
                if (rest < h / 2f) break
                rest -= h
                to++
            }
        } else {
            while (to - 1 >= 0) {
                val h = heights[keyOf(list[to - 1])] ?: break
                if (-rest < h / 2f) break
                rest += h
                to--
            }
        }
        return to
    }

    val from = dragging?.let { d -> items.indexOfFirst { keyOf(it) == d } } ?: -1
    val to = if (from >= 0) target(from, items) else -1

    Column(modifier) {
        items.forEachIndexed { index, item ->
            val k = keyOf(item)
            key(k) {
                val isDragged = k == dragging
                val lineTop = from >= 0 && to < from && index == to
                val lineBottom = from >= 0 && to > from && index == to
                val handle = if (enabled) {
                    Modifier.pointerInput(k) {
                        detectDragGestures(
                            onDragStart = {
                                dragging = k
                                offset = 0f
                            },
                            onDragEnd = {
                                val list = latestItems
                                val start = list.indexOfFirst { keyOf(it) == k }
                                if (start >= 0) {
                                    val end = target(start, list)
                                    if (end != start) latestOnMove(list[start], end)
                                }
                                dragging = null
                                offset = 0f
                            },
                            onDragCancel = {
                                dragging = null
                                offset = 0f
                            },
                            onDrag = { change, amount ->
                                change.consume()
                                offset += amount.y
                            },
                        )
                    }
                } else {
                    Modifier
                }
                Box(
                    Modifier
                        .fillMaxWidth()
                        .onSizeChanged { heights[k] = it.height }
                        .zIndex(if (isDragged) 1f else 0f)
                        .graphicsLayer { translationY = if (isDragged) offset else 0f }
                        .background(if (isDragged) p.surface2 else Color.Transparent)
                        .drawWithContent {
                            drawContent()
                            val h = 2.dp.toPx()
                            if (lineTop) drawRect(p.accent, size = Size(size.width, h))
                            if (lineBottom) drawRect(p.accent, topLeft = Offset(0f, size.height - h), size = Size(size.width, h))
                        },
                ) {
                    row(item, handle)
                }
            }
            if (index < items.lastIndex) HorizontalDivider(color = p.line)
        }
    }
}

// ------------------------------------------------------------------ чек-лист

/** Окно с одной строкой ввода: имя категории, текст пункта. */
@Composable
fun TextDialog(
    title: String,
    initial: String,
    label: String,
    confirm: String,
    maxLength: Int,
    onDismiss: () -> Unit,
    onConfirm: (String) -> Unit,
) {
    var text by rememberSaveable { mutableStateOf(initial) }
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { runCatching { focus.requestFocus() } }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            OutlinedTextField(
                value = text,
                onValueChange = { text = it.take(maxLength) },
                label = { Text(label) },
                singleLine = true,
                keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences, imeAction = ImeAction.Done),
                keyboardActions = KeyboardActions(onDone = { if (text.isNotBlank()) onConfirm(text) }),
                modifier = Modifier.fillMaxWidth().focusRequester(focus),
            )
        },
        confirmButton = {
            TextButton(onClick = { onConfirm(text) }, enabled = text.isNotBlank()) { Text(confirm) }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) }
        },
    )
}

/** Чек-лист в карточке: отметка, текст — нажатием, порядок — перетаскиванием за ручку. */
@Composable
fun ChecklistBlock(
    item: Item,
    onAdd: (String) -> Unit,
    onToggle: (ChecklistEntry) -> Unit,
    onEdit: (ChecklistEntry, String) -> Unit,
    onRemove: (ChecklistEntry) -> Unit,
    onMove: (ChecklistEntry, Int) -> Unit,
) {
    val p = LocalPalette.current
    val editable = !item.inTrash
    val entries = remember(item.checklist) { item.checklist.sortedBy { it.position } }
    if (entries.isEmpty() && !editable) return
    var adding by rememberSaveable(item.id) { mutableStateOf("") }
    var editing by remember { mutableStateOf<ChecklistEntry?>(null) }

    val done = entries.count { it.done }
    SectionTitle(
        if (entries.isEmpty()) stringResource(R.string.checklist) else stringResource(R.string.checklist_title, done, entries.size),
    )
    Column(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(p.surface),
    ) {
        ReorderableColumn(entries, keyOf = { it.id }, enabled = editable, onMove = onMove) { entry, handle ->
            Row(Modifier.fillMaxWidth().padding(end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                if (editable) {
                    Box(handle.padding(start = 10.dp, top = 12.dp, bottom = 12.dp, end = 2.dp)) {
                        Icon(
                            Icons.Filled.Menu,
                            contentDescription = stringResource(R.string.checklist_reorder),
                            tint = p.ink3,
                            modifier = Modifier.size(18.dp),
                        )
                    }
                }
                Checkbox(
                    checked = entry.done,
                    onCheckedChange = { onToggle(entry) },
                    enabled = editable,
                    colors = CheckboxDefaults.colors(checkedColor = p.ok, uncheckedColor = p.ink3),
                )
                Text(
                    entry.text,
                    style = MaterialTheme.typography.bodyLarge,
                    color = if (entry.done) p.ink3 else p.ink,
                    textDecoration = if (entry.done) TextDecoration.LineThrough else null,
                    modifier = Modifier
                        .weight(1f)
                        .clickable(enabled = editable) { editing = entry }
                        .padding(vertical = 10.dp),
                )
                if (editable) {
                    IconButton(onClick = { onRemove(entry) }) {
                        Icon(
                            Icons.Filled.Close,
                            contentDescription = stringResource(R.string.checklist_remove),
                            tint = p.ink3,
                            modifier = Modifier.size(18.dp),
                        )
                    }
                }
            }
        }
        if (editable) {
            if (entries.isNotEmpty()) HorizontalDivider(color = p.line)
            val submit: () -> Unit = {
                if (adding.isNotBlank()) {
                    onAdd(adding)
                    adding = ""
                }
            }
            OutlinedTextField(
                value = adding,
                onValueChange = { adding = it.replace('\n', ' ').take(ContentRules.MAX_CHECKLIST_TEXT) },
                placeholder = { Text(stringResource(R.string.checklist_add)) },
                singleLine = true,
                keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences, imeAction = ImeAction.Done),
                // Своё действие по «Готово»: клавиатура не прячется — можно добавить следующий пункт.
                keyboardActions = KeyboardActions(onDone = { submit() }),
                trailingIcon = {
                    if (adding.isNotBlank()) {
                        IconButton(onClick = submit) {
                            Icon(Icons.Filled.Add, contentDescription = stringResource(R.string.checklist_add), tint = p.accent)
                        }
                    }
                },
                modifier = Modifier.fillMaxWidth().padding(8.dp),
            )
        }
    }

    editing?.let { entry ->
        TextDialog(
            title = stringResource(R.string.checklist),
            initial = entry.text,
            label = stringResource(R.string.checklist_add),
            confirm = stringResource(R.string.action_save),
            maxLength = ContentRules.MAX_CHECKLIST_TEXT,
            onDismiss = { editing = null },
            onConfirm = { text ->
                onEdit(entry, text)
                editing = null
            },
        )
    }
}

// ------------------------------------------------------------------ вложения

private fun fileIcon(a: Attachment): String = when {
    a.mime.startsWith("image/") -> "🖼"
    a.mime == "application/pdf" -> "📄"
    a.mime.startsWith("audio/") || a.mime.startsWith("video/") -> "🎞"
    else -> "📎"
}

/** Вложения в карточке: нажатие — открыть; ⋮ — сохранить копию или убрать. */
@Composable
fun AttachmentsBlock(
    item: Item,
    files: FilesState,
    busy: String?,
    onAdd: () -> Unit,
    onOpen: (Attachment) -> Unit,
    onSave: (Attachment) -> Unit,
    onRemove: (Attachment) -> Unit,
) {
    val context = LocalContext.current
    val p = LocalPalette.current
    val editable = !item.inTrash
    if (item.attachments.isEmpty() && !editable) return
    var confirm by remember { mutableStateOf<Attachment?>(null) }

    val count = item.attachments.size
    SectionTitle(
        if (count == 0) stringResource(R.string.attachments) else context.resources.getQuantityString(R.plurals.attachments_count, count, count),
    )
    Column(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(p.surface),
    ) {
        for (a in item.attachments) {
            var menu by remember(a.id) { mutableStateOf(false) }
            val state = when {
                a.id in files.pending -> stringResource(R.string.attachment_pending)
                a.id !in files.local && !a.uploaded -> stringResource(R.string.attachment_remote_pending)
                else -> null
            }
            Row(
                Modifier
                    .fillMaxWidth()
                    .clickable(enabled = busy != a.id) { onOpen(a) }
                    .padding(start = 14.dp, top = 8.dp, bottom = 8.dp, end = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(fileIcon(a), style = MaterialTheme.typography.titleMedium)
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text(a.name, style = MaterialTheme.typography.bodyLarge, color = p.ink, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(
                        listOfNotNull(Format.fileSize(context, a.size), state).joinToString(" · "),
                        style = MaterialTheme.typography.bodySmall,
                        color = p.ink3,
                    )
                }
                if (busy == a.id) {
                    CircularProgressIndicator(Modifier.size(20.dp), color = p.accent, strokeWidth = 2.dp)
                }
                Box {
                    IconButton(onClick = { menu = true }) {
                        Icon(Icons.Filled.MoreVert, contentDescription = stringResource(R.string.menu), tint = p.ink3)
                    }
                    DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.attachment_open)) },
                            onClick = {
                                menu = false
                                onOpen(a)
                            },
                        )
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.attachment_save)) },
                            onClick = {
                                menu = false
                                onSave(a)
                            },
                        )
                        if (editable) {
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.attachment_remove), color = p.burning) },
                                onClick = {
                                    menu = false
                                    confirm = a
                                },
                            )
                        }
                    }
                }
            }
            HorizontalDivider(color = p.line)
        }
        if (editable) {
            Text(
                "+ " + stringResource(R.string.attach_file),
                style = MaterialTheme.typography.labelLarge,
                color = p.accent,
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable(onClick = onAdd)
                    .padding(horizontal = 14.dp, vertical = 14.dp),
            )
        }
    }

    confirm?.let { a ->
        AlertDialog(
            onDismissRequest = { confirm = null },
            title = { Text(stringResource(R.string.attachment_remove_title, a.name)) },
            text = { Text(stringResource(R.string.attachment_remove_text)) },
            confirmButton = {
                TextButton(onClick = {
                    confirm = null
                    onRemove(a)
                }) { Text(stringResource(R.string.attachment_remove), color = p.burning) }
            },
            dismissButton = {
                TextButton(onClick = { confirm = null }) { Text(stringResource(R.string.cancel)) }
            },
        )
    }
}

fun attachProblemText(context: android.content.Context, problem: AttachProblem): String = when (problem) {
    AttachProblem.TOO_LARGE -> context.getString(R.string.attachment_too_large)
    AttachProblem.TOO_MANY -> context.getString(R.string.attachment_too_many)
    AttachProblem.EMPTY -> context.getString(R.string.attachment_empty)
    AttachProblem.NO_ITEM, AttachProblem.UNREADABLE -> context.getString(R.string.attachment_failed, problem.name.lowercase())
}

fun fetchProblemText(context: android.content.Context, problem: FetchProblem): String = when (problem) {
    FetchProblem.NOT_UPLOADED -> context.getString(R.string.attachment_not_uploaded)
    FetchProblem.OFFLINE -> context.getString(R.string.attachment_offline)
    FetchProblem.NOT_SIGNED_IN -> context.getString(R.string.attachment_not_signed_in)
    FetchProblem.DAMAGED -> context.getString(R.string.attachment_damaged)
    FetchProblem.UNKNOWN -> context.getString(R.string.attachment_failed, problem.name.lowercase())
}

// ---------------------------------------------------------------- редактор

/** Метка категории: точка её цвета; выбранная — с рамкой её цвета. */
@Composable
fun CategoryChip(category: Category, selected: Boolean, onClick: () -> Unit) {
    val p = LocalPalette.current
    val shape = RoundedCornerShape(50)
    val color = colorOf(category.color)
    Row(
        Modifier
            .clip(shape)
            .border(1.dp, if (selected) color else p.line, shape)
            .background(if (selected) color.copy(alpha = 0.16f) else p.surface)
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(8.dp).clip(CircleShape).background(color))
        Spacer(Modifier.width(7.dp))
        Text(category.name, style = MaterialTheme.typography.labelLarge, color = p.ink)
    }
}

@Composable
private fun GhostChip(label: String, onClick: () -> Unit) {
    val p = LocalPalette.current
    val shape = RoundedCornerShape(50)
    Box(
        Modifier
            .clip(shape)
            .border(1.dp, p.ink3.copy(alpha = 0.6f), shape)
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 8.dp),
    ) {
        Text(label, style = MaterialTheme.typography.labelLarge, color = p.ink2)
    }
}

/** Выбор категорий записи; «+ Новая категория» — завести сразу отсюда. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun CategoryPicker(categories: List<Category>, selected: List<String>, onToggle: (String) -> Unit, onNew: () -> Unit) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        for (c in categories) CategoryChip(c, selected = c.id in selected, onClick = { onToggle(c.id) })
        GhostChip("+ " + stringResource(R.string.category_new), onClick = onNew)
    }
}

/** Теги: «Готово» или запятая — добавить; ниже — подсказки из уже известных тегов. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun TagEditor(tags: List<String>, suggestions: List<String>, onChange: (List<String>) -> Unit) {
    val p = LocalPalette.current
    var text by rememberSaveable { mutableStateOf("") }
    val add: (String) -> Unit = { raw ->
        val next = ContentRules.cleanTags(tags + raw)
        text = ""
        if (next != tags) onChange(next)
    }

    if (tags.isNotEmpty()) {
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier.padding(bottom = 8.dp),
        ) {
            for (tag in tags) {
                Row(
                    Modifier
                        .clip(RoundedCornerShape(50))
                        .background(p.surface2)
                        .padding(start = 12.dp, end = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text("#$tag", style = MaterialTheme.typography.labelLarge, color = p.ink)
                    IconButton(onClick = { onChange(tags - tag) }, modifier = Modifier.size(32.dp)) {
                        Icon(
                            Icons.Filled.Close,
                            contentDescription = stringResource(R.string.tag_remove, tag),
                            tint = p.ink2,
                            modifier = Modifier.size(16.dp),
                        )
                    }
                }
            }
        }
    }
    OutlinedTextField(
        value = text,
        onValueChange = { value ->
            if (value.endsWith(",") || value.endsWith("\n")) add(value.dropLast(1)) else text = value.take(ContentRules.MAX_TAG)
        },
        placeholder = { Text(stringResource(R.string.tags_hint)) },
        singleLine = true,
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
        keyboardActions = KeyboardActions(onDone = { if (text.isNotBlank()) add(text) }),
        modifier = Modifier.fillMaxWidth(),
    )
    val typed = Search.fold(text.trim().removePrefix("#"))
    val hints = remember(suggestions, tags, typed) {
        suggestions.filter { s -> tags.none { it.equals(s, ignoreCase = true) } && Search.fold(s).startsWith(typed) }.take(8)
    }
    if (hints.isNotEmpty()) {
        Spacer(Modifier.height(8.dp))
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            for (s in hints) GhostChip("#$s", onClick = { add(s) })
        }
    }
}

/** Выбор цвета категории. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ColorDialog(current: String, onDismiss: () -> Unit, onPick: (String) -> Unit) {
    val p = LocalPalette.current
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.category_color)) },
        text = {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(14.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                for (color in ContentRules.COLORS) {
                    val on = color.equals(current, ignoreCase = true)
                    Box(
                        Modifier
                            .size(40.dp)
                            .clip(CircleShape)
                            .border(if (on) 3.dp else 0.dp, if (on) p.ink else Color.Transparent, CircleShape)
                            .padding(if (on) 5.dp else 0.dp)
                            .clip(CircleShape)
                            .background(colorOf(color))
                            .clickable { onPick(color) },
                    )
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) }
        },
    )
}
