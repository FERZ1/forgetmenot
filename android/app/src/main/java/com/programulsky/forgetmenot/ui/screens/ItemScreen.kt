package com.programulsky.forgetmenot.ui.screens

import android.app.DatePickerDialog
import android.app.TimePickerDialog
import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.programulsky.forgetmenot.R
import com.programulsky.forgetmenot.domain.Alert
import com.programulsky.forgetmenot.domain.AppTime
import com.programulsky.forgetmenot.domain.Attachment
import com.programulsky.forgetmenot.domain.Item
import com.programulsky.forgetmenot.domain.Lists
import com.programulsky.forgetmenot.domain.MoneyRules
import com.programulsky.forgetmenot.domain.Reminders
import com.programulsky.forgetmenot.domain.ServerRules
import com.programulsky.forgetmenot.domain.Status
import com.programulsky.forgetmenot.domain.UrgencyScale
import com.programulsky.forgetmenot.sync.FetchException
import com.programulsky.forgetmenot.ui.Format
import com.programulsky.forgetmenot.ui.MainViewModel
import com.programulsky.forgetmenot.ui.Navigator
import com.programulsky.forgetmenot.ui.components.AiBlock
import com.programulsky.forgetmenot.ui.components.AttachmentsBlock
import com.programulsky.forgetmenot.ui.components.ChecklistBlock
import com.programulsky.forgetmenot.ui.components.ConflictBlock
import com.programulsky.forgetmenot.ui.components.ContentPills
import com.programulsky.forgetmenot.ui.components.FmnIcons
import com.programulsky.forgetmenot.ui.components.MarkdownText
import com.programulsky.forgetmenot.ui.components.PriorityLabel
import com.programulsky.forgetmenot.ui.components.ProgressLine
import com.programulsky.forgetmenot.ui.components.RepeatBlock
import com.programulsky.forgetmenot.ui.components.ServerBlock
import com.programulsky.forgetmenot.ui.components.aiInsertHeading
import com.programulsky.forgetmenot.ui.components.approxMonthly
import com.programulsky.forgetmenot.ui.components.attachProblemText
import com.programulsky.forgetmenot.ui.components.copyIp
import com.programulsky.forgetmenot.ui.components.fetchProblemText
import com.programulsky.forgetmenot.ui.components.openPanel
import com.programulsky.forgetmenot.ui.components.priceText
import com.programulsky.forgetmenot.ui.components.showUndo
import com.programulsky.forgetmenot.ui.theme.LocalPalette
import java.io.IOException
import java.time.Instant
import java.time.LocalDateTime
import kotlin.math.roundToInt
import kotlinx.coroutines.launch

/** Карточка задачи: срок с полосой пройденного времени, текст, чек-лист, вложения, напоминания, действия. */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun ItemScreen(vm: MainViewModel, id: String, nav: Navigator) {
    val items by vm.items.collectAsStateWithLifecycle()
    val now by vm.now.collectAsStateWithLifecycle()
    val settings by vm.settings.collectAsStateWithLifecycle()
    val conflicts by vm.conflicts.collectAsStateWithLifecycle()
    val files by vm.files.collectAsStateWithLifecycle()
    val ai by vm.ai.collectAsStateWithLifecycle()
    val account by vm.account.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val p = LocalPalette.current
    val item = items?.firstOrNull { it.id == id }
    val conflict = conflicts.firstOrNull { it.id == id }
    var menu by remember { mutableStateOf(false) }
    var postponeMenu by remember { mutableStateOf(false) }
    var confirmDelete by remember { mutableStateOf(false) }
    val snackbar = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf<String?>(null) }
    var saving by remember { mutableStateOf<Attachment?>(null) }
    // Названия моделей ИИ — из настроек сервера.
    LaunchedEffect(item?.ai != null) { if (item?.ai != null) vm.refreshAi() }

    // Файлы выбираются системным окном: приложение видит только то, что человек выбрал сам.
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if (uris.isNotEmpty()) {
            vm.attach(id, uris) { _, problem ->
                if (problem != null) scope.launch { snackbar.showSnackbar(attachProblemText(context, problem)) }
            }
        }
    }
    val saver = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { target ->
        val attachment = saving
        saving = null
        if (target != null && attachment != null) {
            scope.launch {
                busy = attachment.id
                try {
                    vm.saveAttachment(id, attachment, target)
                } catch (e: FetchException) {
                    snackbar.showSnackbar(fetchProblemText(context, e.problem))
                } catch (e: IOException) {
                    snackbar.showSnackbar(context.getString(R.string.attachment_failed, e.message.orEmpty()))
                } finally {
                    busy = null
                }
            }
        }
    }

    val openAttachment: (Attachment) -> Unit = { attachment ->
        scope.launch {
            busy = attachment.id
            try {
                val file = vm.openableCopy(id, attachment)
                val uri = FileProvider.getUriForFile(context, "${context.packageName}.files", file)
                val intent = Intent(Intent.ACTION_VIEW)
                    .setDataAndType(uri, attachment.mime)
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                try {
                    context.startActivity(intent)
                } catch (e: ActivityNotFoundException) {
                    // Для такого типа нет приложения — пусть система предложит любое.
                    context.startActivity(
                        Intent(Intent.ACTION_VIEW).setDataAndType(uri, "*/*").addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION),
                    )
                }
            } catch (e: FetchException) {
                snackbar.showSnackbar(fetchProblemText(context, e.problem))
            } catch (e: ActivityNotFoundException) {
                snackbar.showSnackbar(context.getString(R.string.attachment_failed, attachment.name))
            } catch (e: IllegalArgumentException) {
                snackbar.showSnackbar(context.getString(R.string.attachment_failed, attachment.name))
            } finally {
                busy = null
            }
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {},
                navigationIcon = {
                    IconButton(onClick = { nav.back() }) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(R.string.back))
                    }
                },
                actions = {
                    if (item != null && !item.inTrash) {
                        // Закрепить наверху списков (0.10.0) — на всех устройствах.
                        if (item.isOpen) {
                            IconButton(onClick = {
                                val pinned = !item.pinned
                                vm.setPinned(item.id, pinned)
                                scope.launch {
                                    snackbar.showUndo(
                                        context.getString(if (pinned) R.string.snack_pinned else R.string.snack_unpinned),
                                        context.getString(R.string.undo),
                                    ) { vm.setPinned(item.id, !pinned) }
                                }
                            }) {
                                Icon(
                                    if (item.pinned) FmnIcons.Pin else FmnIcons.PinOutline,
                                    contentDescription = stringResource(if (item.pinned) R.string.item_unpin else R.string.item_pin),
                                    tint = if (item.pinned) LocalPalette.current.accent else LocalContentColor.current,
                                )
                            }
                        }
                        IconButton(onClick = { if (item.server != null) nav.editServer(item.id) else nav.edit(item.id) }) {
                            Icon(Icons.Filled.Edit, contentDescription = stringResource(R.string.edit))
                        }
                        IconButton(onClick = { menu = true }) {
                            Icon(Icons.Filled.MoreVert, contentDescription = stringResource(R.string.menu))
                        }
                        DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                            val server = item.server != null
                            if (item.isOpen && !server && Lists.effectiveStatus(item, now) == Status.PLANNED) {
                                DropdownMenuItem(
                                    text = { Text(stringResource(R.string.action_take)) },
                                    onClick = { menu = false; vm.setStatus(item.id, Status.ACTIVE) },
                                )
                            }
                            if (item.isOpen && !server) {
                                DropdownMenuItem(
                                    text = { Text(stringResource(R.string.action_cancel_task)) },
                                    onClick = { menu = false; vm.setStatus(item.id, Status.CANCELLED) },
                                )
                            }
                            // Серверы (этап 8): сервер отключают, а не отменяют; платёж можно сделать сервером.
                            if (item.isOpen && server) {
                                DropdownMenuItem(
                                    text = { Text(stringResource(R.string.server_disable)) },
                                    onClick = {
                                        menu = false
                                        vm.setStatus(item.id, Status.CANCELLED)
                                        scope.launch {
                                            snackbar.showUndo(context.getString(R.string.server_disabled), context.getString(R.string.undo)) { vm.put(item) }
                                        }
                                    },
                                )
                            }
                            if (!server && item.money != null && item.isOpen && ServerRules.visible(settings.servers, items.orEmpty())) {
                                DropdownMenuItem(
                                    text = { Text(stringResource(R.string.server_make)) },
                                    onClick = { menu = false; nav.editServer(item.id) },
                                )
                            }
                            if (server) {
                                DropdownMenuItem(
                                    text = { Text(stringResource(R.string.server_unmake)) },
                                    onClick = {
                                        menu = false
                                        vm.put(item.copy(server = null, updatedAt = Instant.now()))
                                        scope.launch {
                                            snackbar.showUndo(context.getString(R.string.server_unmade), context.getString(R.string.undo)) { vm.put(item) }
                                        }
                                    },
                                )
                            }
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.action_trash)) },
                                onClick = {
                                    menu = false
                                    vm.trash(item.id)
                                    nav.back()
                                },
                            )
                        }
                    }
                },
            )
        },
        snackbarHost = { SnackbarHost(snackbar) },
    ) { padding ->
        if (item == null) {
            Box(Modifier.padding(padding).fillMaxSize()) {
                if (items != null) {
                    Text(stringResource(R.string.item_missing), color = p.ink2, modifier = Modifier.padding(24.dp))
                }
            }
        } else {
            Column(
                Modifier
                    .padding(padding)
                    .fillMaxSize()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 20.dp, vertical = 8.dp),
            ) {
                if (conflict != null) {
                    // Запись поменяли и здесь, и на другом устройстве — сначала выбрать версию.
                    ConflictBlock(
                        local = item,
                        conflict = conflict,
                        now = now,
                        onKeepMine = { vm.keepMine(item.id) },
                        onTakeServer = {
                            vm.takeServer(item.id)
                            // Согласились с удалением на другом устройстве — карточки больше нет.
                            if (conflict.serverJson == null) nav.back()
                        },
                    )
                    Spacer(Modifier.height(16.dp))
                }
                SelectionContainer {
                    Text(item.title, style = MaterialTheme.typography.headlineSmall, color = p.ink)
                }
                Spacer(Modifier.height(8.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    PriorityLabel(item.priority)
                    val status = Lists.effectiveStatus(item, now)
                    if (item.inTrash) {
                        Text(stringResource(R.string.in_trash), style = MaterialTheme.typography.bodyMedium, color = p.ink3)
                    } else if (status != Status.PLANNED) {
                        Text(
                            Format.status(context, status),
                            style = MaterialTheme.typography.bodyMedium,
                            color = if (status == Status.ACTIVE) p.accent else p.ink3,
                        )
                    }
                }

                if (item.server != null) {
                    Spacer(Modifier.height(16.dp))
                    ServerBlock(
                        item,
                        onCopyIp = { ip ->
                            // Android 13+ сам показывает, что скопировано.
                            if (copyIp(context, ip) && Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
                                scope.launch { snackbar.showSnackbar(context.getString(R.string.server_ip_copied)) }
                            }
                        },
                        onOpenPanel = { link ->
                            if (!openPanel(context, link)) scope.launch { snackbar.showSnackbar(context.getString(R.string.link_open_failed)) }
                        },
                    )
                }
                if (item.money != null) {
                    Spacer(Modifier.height(16.dp))
                    MoneyBlock(item, items.orEmpty(), now, onOpen = { nav.open(it) })
                }
                val deadline = item.deadlineAt
                if (deadline != null) {
                    Spacer(Modifier.height(16.dp))
                    DeadlineBlock(item, deadline, now)
                }
                RepeatBlock(item)

                if (item.body.isNotBlank()) {
                    Spacer(Modifier.height(16.dp))
                    SelectionContainer {
                        MarkdownText(item.body)
                    }
                }

                ChecklistBlock(
                    item = item,
                    onAdd = { text -> vm.checkAdd(item.id, text) },
                    onToggle = { entry -> vm.checkToggle(item.id, entry.id, !entry.done) },
                    onEdit = { entry, text -> vm.checkEdit(item.id, entry.id, text) },
                    onRemove = { entry -> vm.checkRemove(item.id, entry.id) },
                    onMove = { entry, index -> vm.checkMove(item.id, entry.id, index) },
                )
                ContentPills(item)
                AttachmentsBlock(
                    item = item,
                    files = files,
                    busy = busy,
                    onAdd = { picker.launch(arrayOf("*/*")) },
                    onOpen = openAttachment,
                    onSave = { attachment ->
                        saving = attachment
                        saver.launch(attachment.name)
                    },
                    onRemove = { attachment -> vm.detach(item.id, attachment.id) },
                )
                AiBlock(
                    item = item,
                    state = ai,
                    signedIn = account != null,
                    now = now,
                    onAskAgain = {
                        vm.aiAskAgain(item.id) { asked ->
                            if (asked) scope.launch { snackbar.showSnackbar(context.getString(R.string.ai_asked_again)) }
                        }
                    },
                    onCopy = { text ->
                        copyAnswer(context, text)
                        // Android 13+ сам показывает, что скопировано.
                        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
                            scope.launch { snackbar.showSnackbar(context.getString(R.string.ai_copied)) }
                        }
                    },
                    onInsert = {
                        val heading = aiInsertHeading(context, item, ai)
                        if (heading != null) {
                            vm.aiInsertAnswer(item, heading)
                            scope.launch {
                                snackbar.showUndo(context.getString(R.string.ai_inserted), context.getString(R.string.undo)) { vm.put(item) }
                            }
                        }
                    },
                )

                if (deadline != null && item.reminders.isNotEmpty()) {
                    Spacer(Modifier.height(20.dp))
                    Text(stringResource(R.string.field_reminders), style = MaterialTheme.typography.titleSmall, color = p.ink2)
                    Spacer(Modifier.height(8.dp))
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        val pills = item.reminders.map { Format.reminder(context, it) } +
                            listOfNotNull(if (item.alert == Alert.QUIET) stringResource(R.string.alert_quiet) else null)
                        for (label in pills) {
                            Text(
                                label,
                                style = MaterialTheme.typography.labelLarge,
                                color = p.ink,
                                modifier = Modifier
                                    .clip(RoundedCornerShape(50))
                                    .background(p.surface2)
                                    .padding(horizontal = 12.dp, vertical = 6.dp),
                            )
                        }
                    }
                    if (item.isOpen && Reminders.anySilent(deadline, item.reminders, now, item.priority, settings.quiet)) {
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
                }

                val snooze = item.snoozeAt
                if (item.isOpen && snooze != null && snooze.isAfter(now)) {
                    Spacer(Modifier.height(12.dp))
                    Text(
                        stringResource(R.string.snoozed_until, Format.time(snooze)),
                        style = MaterialTheme.typography.bodyMedium,
                        color = p.accent,
                    )
                }

                Spacer(Modifier.height(28.dp))
                when {
                    item.inTrash -> Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        Button(onClick = { vm.restore(item.id) }) { Text(stringResource(R.string.action_restore)) }
                        TextButton(onClick = { confirmDelete = true }) {
                            Text(stringResource(R.string.action_delete_forever), color = p.burning)
                        }
                    }
                    // Сервер без оплаты — не задача: ни «Готово», ни «Отложить».
                    item.isOpen && item.server != null && item.money == null -> Unit
                    item.isOpen -> Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        Button(
                            onClick = {
                                // Повторяющаяся задача не закрывается, а переезжает — подтверждение говорит, куда.
                                val message = Format.doneMessage(context, item, Instant.now())
                                vm.markDone(item.id)
                                scope.launch { snackbar.showUndo(message, context.getString(R.string.undo)) { vm.undoDone(item) } }
                            },
                            colors = ButtonDefaults.buttonColors(containerColor = p.ok),
                            modifier = Modifier.weight(1f),
                        ) { Text(stringResource(if (item.money != null) R.string.action_paid else R.string.action_done_card)) }
                        if (deadline != null) {
                            Box(Modifier.weight(1f)) {
                                OutlinedButton(onClick = { postponeMenu = true }, modifier = Modifier.fillMaxWidth()) {
                                    Text(stringResource(R.string.action_postpone))
                                }
                                DropdownMenu(expanded = postponeMenu, onDismissRequest = { postponeMenu = false }) {
                                    DropdownMenuItem(
                                        text = { Text(stringResource(R.string.postpone_hour)) },
                                        onClick = { postponeMenu = false; vm.postponeByHours(item, 1) },
                                    )
                                    DropdownMenuItem(
                                        text = { Text(stringResource(R.string.postpone_3_hours)) },
                                        onClick = { postponeMenu = false; vm.postponeByHours(item, 3) },
                                    )
                                    DropdownMenuItem(
                                        text = { Text(stringResource(R.string.postpone_day)) },
                                        onClick = { postponeMenu = false; vm.postponeByDay(item) },
                                    )
                                    DropdownMenuItem(
                                        text = { Text(stringResource(R.string.postpone_pick)) },
                                        onClick = {
                                            postponeMenu = false
                                            pickDateTime(context, deadline) { picked -> vm.setDeadline(item.id, picked) }
                                        },
                                    )
                                }
                            }
                        }
                    }
                    else -> OutlinedButton(onClick = { vm.setStatus(item.id, Status.PLANNED) }) {
                        Text(stringResource(if (item.server != null) R.string.server_enable else R.string.action_reopen))
                    }
                }
                Spacer(Modifier.height(40.dp))
            }
        }
    }

    if (confirmDelete && item != null) {
        AlertDialog(
            onDismissRequest = { confirmDelete = false },
            title = { Text(stringResource(R.string.delete_forever_title)) },
            text = { Text(stringResource(R.string.delete_forever_text)) },
            confirmButton = {
                TextButton(onClick = {
                    confirmDelete = false
                    vm.deleteForever(item.id)
                    nav.back()
                }) { Text(stringResource(R.string.action_delete_forever), color = p.burning) }
            },
            dismissButton = {
                TextButton(onClick = { confirmDelete = false }) { Text(stringResource(R.string.cancel)) }
            },
        )
    }
}

@Composable
private fun DeadlineBlock(item: Item, deadline: Instant, now: Instant) {
    val context = LocalContext.current
    val p = LocalPalette.current
    val urgency = UrgencyScale.of(item, now)
    val progress = UrgencyScale.progress(item.createdAt, deadline, now)
    Column(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(p.surface)
            .padding(16.dp),
    ) {
        if (item.server != null) {
            Text(stringResource(R.string.server_next_payment), style = MaterialTheme.typography.bodySmall, color = p.ink2)
            Spacer(Modifier.height(2.dp))
        }
        Text(Format.deadlineLong(context, deadline, now), style = MaterialTheme.typography.titleMedium, color = p.ink)
        if (item.isOpen) {
            Spacer(Modifier.height(4.dp))
            Row(Modifier.fillMaxWidth()) {
                Text(
                    Format.remaining(context, deadline, now),
                    style = MaterialTheme.typography.bodyMedium,
                    color = p.ink2,
                    modifier = Modifier.weight(1f),
                )
                Text("${(progress * 100).roundToInt()} %", style = MaterialTheme.typography.bodyMedium, color = p.ink2)
            }
            Spacer(Modifier.height(10.dp))
            ProgressLine(progress.toFloat(), p.urgency(urgency))
        }
    }
}

/** Сумма записи: у платежа — статья и оплаты, у траты — день и платёж, за который она. */
@Composable
private fun MoneyBlock(item: Item, items: List<Item>, now: Instant, onOpen: (String) -> Unit) {
    val context = LocalContext.current
    val p = LocalPalette.current
    val money = item.money ?: return
    val payment = money.of?.let { id -> items.firstOrNull { it.id == id } }
    val paid = if (item.status != Status.DONE) MoneyRules.paidFor(items, item.id).take(6) else emptyList()
    Column(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(p.surface)
            .padding(16.dp),
    ) {
        Text(
            if (item.server != null) priceText(context, item) else MoneyRules.format(money),
            style = MaterialTheme.typography.headlineSmall,
            color = p.ink,
        )
        val approx = if (item.server != null) approxMonthly(context, money, item.repeat) else null
        if (approx != null) {
            Spacer(Modifier.height(2.dp))
            Text(approx, style = MaterialTheme.typography.bodyMedium, color = p.ink2)
        }
        Spacer(Modifier.height(4.dp))
        Text(
            "${MoneyRules.EMOJI[money.category].orEmpty()} ${Format.spend(context, money.category)}",
            style = MaterialTheme.typography.bodyMedium,
            color = p.ink2,
        )
        if (item.status == Status.DONE) {
            Text(
                stringResource(R.string.card_spent_on, Format.deadline(context, item.completedAt ?: item.updatedAt, now)),
                style = MaterialTheme.typography.bodyMedium,
                color = p.ink2,
            )
        }
        if (payment != null) {
            TextButton(onClick = { onOpen(payment.id) }, contentPadding = PaddingValues(0.dp)) {
                Text(stringResource(R.string.card_payment_of, payment.title))
            }
        }
        if (paid.isNotEmpty()) {
            Spacer(Modifier.height(10.dp))
            Text(stringResource(R.string.card_paid_history), style = MaterialTheme.typography.titleSmall, color = p.ink2)
            for (e in paid) {
                Row(Modifier.fillMaxWidth().padding(top = 6.dp)) {
                    Text("✓ ", color = p.ok)
                    Text(
                        Format.deadline(context, e.completedAt ?: e.updatedAt, now),
                        style = MaterialTheme.typography.bodyMedium,
                        color = p.ink,
                        modifier = Modifier.weight(1f),
                    )
                    Text(e.money?.let(MoneyRules::format).orEmpty(), style = MaterialTheme.typography.bodyMedium, color = p.ink2)
                }
            }
        }
    }
}

/** Ответ ИИ — в буфер обмена. */
private fun copyAnswer(context: Context, text: String) {
    val clipboard = context.getSystemService(ClipboardManager::class.java) ?: return
    clipboard.setPrimaryClip(ClipData.newPlainText(context.getString(R.string.ai_answer_title), text))
}

/** Выбор даты и времени системными окнами. Время — московское, как все сроки. */
fun pickDateTime(context: Context, initial: Instant, onPicked: (Instant) -> Unit) {
    val start = initial.atZone(AppTime.ZONE)
    DatePickerDialog(
        context,
        { _, year, month, day ->
            TimePickerDialog(
                context,
                { _, hour, minute ->
                    onPicked(LocalDateTime.of(year, month + 1, day, hour, minute).atZone(AppTime.ZONE).toInstant())
                },
                start.hour,
                start.minute,
                true,
            ).show()
        },
        start.year,
        start.monthValue - 1,
        start.dayOfMonth,
    ).show()
}
