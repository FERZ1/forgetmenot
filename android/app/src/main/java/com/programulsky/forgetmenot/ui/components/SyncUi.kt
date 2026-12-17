package com.programulsky.forgetmenot.ui.components

import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.programulsky.forgetmenot.R
import com.programulsky.forgetmenot.domain.Item
import com.programulsky.forgetmenot.domain.Priority
import com.programulsky.forgetmenot.domain.Status
import com.programulsky.forgetmenot.sync.ConflictEntity
import com.programulsky.forgetmenot.sync.Protocol
import com.programulsky.forgetmenot.sync.SyncStatus
import com.programulsky.forgetmenot.ui.Format
import com.programulsky.forgetmenot.ui.theme.LocalPalette
import java.time.Instant

/**
 * Индикатор связи с сервером — всегда на виду. Смысловых состояния три:
 * на связи; нет связи и столько-то правок ждут отправки — это обычный режим,
 * а не ошибка, поэтому спокойным цветом; нужен вход — единственное красное.
 */
@Composable
fun SyncIndicator(status: SyncStatus, unsent: Int, onClick: () -> Unit, modifier: Modifier = Modifier) {
    val p = LocalPalette.current
    val (text, color) = when (status) {
        SyncStatus.Off -> return
        SyncStatus.Running -> stringResource(R.string.sync_running) to p.ink3
        is SyncStatus.Ok -> stringResource(R.string.sync_ok) to p.ok
        is SyncStatus.Offline -> if (unsent > 0) {
            stringResource(R.string.sync_offline_pending, unsent) to p.ink2
        } else {
            stringResource(R.string.sync_offline) to p.ink2
        }
        SyncStatus.NeedsLogin -> stringResource(R.string.sync_login) to p.burning
        is SyncStatus.Failed -> stringResource(R.string.sync_failed) to p.pressing
    }
    Row(
        modifier
            .clip(RoundedCornerShape(50))
            .clickable(onClick = onClick)
            .padding(horizontal = 8.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(7.dp).clip(CircleShape).background(color))
        Spacer(Modifier.width(6.dp))
        Text(text, style = MaterialTheme.typography.bodySmall, color = color, maxLines = 1)
    }
}

/** Как состояние связи читается словами — в настройках и на экране сервера. */
@Composable
fun syncStatusText(status: SyncStatus, now: Instant): String {
    val context = LocalContext.current
    return when (status) {
        SyncStatus.Off -> stringResource(R.string.sync_not_connected_text)
        SyncStatus.Running -> stringResource(R.string.sync_running_long)
        is SyncStatus.Ok -> stringResource(R.string.account_last_sync, Format.deadline(context, status.at, now))
        is SyncStatus.Offline -> stringResource(R.string.account_offline)
        SyncStatus.NeedsLogin -> stringResource(R.string.sync_login_long)
        is SyncStatus.Failed -> stringResource(R.string.account_failed, status.message)
    }
}

/**
 * Выбор версии, когда запись поменяли и здесь, и на другом устройстве.
 * Версия выбирается целиком — так решено в спецификации: склеивать половинки
 * двух разных правок одного поля машина не должна.
 */
@Composable
fun ConflictBlock(
    local: Item,
    conflict: ConflictEntity,
    now: Instant,
    onKeepMine: () -> Unit,
    onTakeServer: () -> Unit,
) {
    val p = LocalPalette.current
    val context = LocalContext.current
    val server = remember(conflict.serverJson) {
        conflict.serverJson?.let { json -> runCatching { Protocol.parseItem(json) }.getOrNull() }
    }
    Column(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(p.soon.copy(alpha = 0.14f))
            .padding(14.dp),
    ) {
        Text(
            stringResource(if (server == null) R.string.conflict_deleted_title else R.string.conflict_title),
            style = MaterialTheme.typography.titleSmall,
            color = p.ink,
            fontWeight = FontWeight.SemiBold,
        )
        Spacer(Modifier.height(4.dp))
        Text(
            stringResource(if (server == null) R.string.conflict_deleted_text else R.string.conflict_text),
            style = MaterialTheme.typography.bodySmall,
            color = p.ink2,
        )
        Spacer(Modifier.height(12.dp))
        if (server == null) {
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedButton(onClick = onKeepMine) { Text(stringResource(R.string.conflict_restore_mine)) }
                OutlinedButton(onClick = onTakeServer) {
                    Text(stringResource(R.string.conflict_accept_delete), color = p.burning)
                }
            }
        } else {
            VersionCard(
                header = stringResource(R.string.conflict_this_phone, Format.deadline(context, local.updatedAt, now)),
                title = local.title,
                details = versionDetails(context, local.deadlineAt, local.status, local.priority, now),
                body = local.body,
                onKeep = onKeepMine,
            )
            Spacer(Modifier.height(8.dp))
            VersionCard(
                header = stringResource(
                    R.string.conflict_other_device,
                    server.updatedBy?.takeIf { it.isNotBlank() } ?: stringResource(R.string.conflict_unknown_device),
                    Format.deadline(context, server.updatedAt, now),
                ),
                title = server.title,
                details = versionDetails(context, server.deadlineAt, server.status, server.priority, now),
                body = server.body,
                onKeep = onTakeServer,
            )
        }
    }
}

/** «Срок завтра 10:00 · запланировано · высокий». */
private fun versionDetails(context: Context, deadline: Instant?, status: Status, priority: Priority, now: Instant): String {
    val parts = mutableListOf(
        deadline?.let { Format.deadlineLong(context, it, now) } ?: context.getString(R.string.when_none),
        Format.status(context, status),
    )
    if (priority != Priority.NORMAL) parts += Format.priority(context, priority)
    return parts.joinToString(" · ")
}

@Composable
private fun VersionCard(header: String, title: String, details: String, body: String, onKeep: () -> Unit) {
    val p = LocalPalette.current
    val shape = RoundedCornerShape(12.dp)
    Column(
        Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(p.surface)
            .border(1.dp, p.line, shape)
            .padding(12.dp),
    ) {
        Text(header, style = MaterialTheme.typography.labelMedium, color = p.ink3)
        Spacer(Modifier.height(4.dp))
        Text(title, style = MaterialTheme.typography.bodyLarge, color = p.ink, maxLines = 3, overflow = TextOverflow.Ellipsis)
        Text(details, style = MaterialTheme.typography.bodySmall, color = p.ink2)
        if (body.isNotBlank()) {
            Spacer(Modifier.height(4.dp))
            Text(body, style = MaterialTheme.typography.bodySmall, color = p.ink2, maxLines = 3, overflow = TextOverflow.Ellipsis)
        }
        Spacer(Modifier.height(6.dp))
        OutlinedButton(onClick = onKeep) { Text(stringResource(R.string.conflict_keep_this)) }
    }
}

/** Плашка над списками: есть записи, у которых нужно выбрать версию. */
@Composable
fun ConflictsBanner(count: Int, onClick: () -> Unit) {
    if (count == 0) return
    val p = LocalPalette.current
    Row(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 6.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(p.soon.copy(alpha = 0.16f))
            .clickable(onClick = onClick)
            .padding(14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(8.dp).clip(CircleShape).background(p.soon))
        Spacer(Modifier.width(12.dp))
        Text(
            LocalContext.current.resources.getQuantityString(R.plurals.conflicts_banner, count, count),
            style = MaterialTheme.typography.bodyMedium,
            color = p.ink,
        )
    }
}

/** «forgetmenot.programulsky.com» из «https://forgetmenot.programulsky.com». */
fun serverHost(server: String): String = server.removePrefix("https://").removePrefix("http://").trimEnd('/')
