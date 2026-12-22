package com.programulsky.forgetmenot.ui.components

import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.programulsky.forgetmenot.R
import com.programulsky.forgetmenot.domain.Item
import com.programulsky.forgetmenot.domain.Money
import com.programulsky.forgetmenot.domain.MoneyRules
import com.programulsky.forgetmenot.domain.Period
import com.programulsky.forgetmenot.domain.Repeat
import com.programulsky.forgetmenot.domain.ServerField
import com.programulsky.forgetmenot.domain.ServerGrouping
import com.programulsky.forgetmenot.domain.ServerRules
import com.programulsky.forgetmenot.domain.Urgency
import com.programulsky.forgetmenot.domain.UrgencyScale
import com.programulsky.forgetmenot.ui.Format
import com.programulsky.forgetmenot.ui.theme.LocalPalette
import java.time.Instant

// Серверы (этап 8): строка раздела и сведения в карточке. Те же подписи — у
// компьютера (windows/src/panel/servers.tsx).

/** «900 ₽ в месяц», «2 700 ₽ в квартал»; другой повтор — словами, без повтора — просто сумма. */
fun priceText(context: Context, item: Item): String {
    val money = item.money ?: return context.getString(R.string.servers_no_payment)
    val price = MoneyRules.format(money)
    val repeat = item.repeat
    return when (ServerRules.periodOf(repeat)) {
        Period.MONTH -> context.getString(R.string.price_month, price)
        Period.QUARTER -> context.getString(R.string.price_quarter, price)
        Period.HALF -> context.getString(R.string.price_half, price)
        Period.YEAR -> context.getString(R.string.price_year, price)
        null -> if (repeat != null) "$price · ${Format.repeatText(context, repeat)}" else price
    }
}

/** «≈ 900 ₽ в месяц» — для оплаты не помесячно; помесячно или без повтора — ничего. */
fun approxMonthly(context: Context, money: Money?, repeat: Repeat?): String? {
    if (money == null || repeat == null || ServerRules.periodOf(repeat) == Period.MONTH) return null
    val amount = MoneyRules.monthlyEquivalent(money.amount, repeat)
    return if (amount == 0L) null else context.getString(R.string.servers_month_total, MoneyRules.format(amount, money.currency))
}

/** Подпись пустой группы: «Без назначения», «Хостинг не указан», «Страна не указана». */
fun emptyTitle(context: Context, field: ServerField): String = context.getString(
    when (field) {
        ServerField.GROUP -> R.string.servers_no_group
        ServerField.HOSTING -> R.string.servers_no_hosting
        else -> R.string.servers_no_location
    },
)

/** Первый адрес — в буфер обмена. Android 13+ сам показывает, что скопировано. */
fun copyIp(context: Context, ip: String): Boolean {
    val clipboard = context.getSystemService(ClipboardManager::class.java) ?: return false
    clipboard.setPrimaryClip(ClipData.newPlainText(context.getString(R.string.server_ip), ServerRules.firstIp(ip)))
    return true
}

/** Панель хостинга — в браузере. Только http и https: другое не открывается вовсе. */
fun openPanel(context: Context, link: String): Boolean {
    if (!ServerRules.validLink(link)) return false
    return try {
        context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(link.trim())).addCategory(Intent.CATEGORY_BROWSABLE))
        true
    } catch (e: ActivityNotFoundException) {
        false
    }
}

/** Строка раздела: название и цена, страна (или назначение), адрес и характеристики, следующая оплата. */
@Composable
fun ServerRow(item: Item, by: ServerGrouping, now: Instant, onClick: () -> Unit) {
    val p = LocalPalette.current
    val context = LocalContext.current
    val s = item.server ?: return
    val urgency = UrgencyScale.of(item, now)
    val deadline = item.deadlineAt
    val due = item.isOpen && item.money != null && deadline != null
    val meta = listOf(s.field(by.rowField), s.ip, s.specs).map { it.trim() }.filter { it.isNotEmpty() }
    Row(
        Modifier
            .fillMaxWidth()
            .height(IntrinsicSize.Min)
            .background(p.surface)
            .clickable(onClick = onClick),
    ) {
        Box(
            Modifier
                .width(4.dp)
                .fillMaxHeight()
                .background(if (due) p.urgency(urgency) else Color.Transparent),
        )
        Column(Modifier.weight(1f).padding(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    item.title,
                    style = MaterialTheme.typography.bodyLarge,
                    color = if (item.isOpen) p.ink else p.ink3,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                Spacer(Modifier.width(10.dp))
                Text(
                    priceText(context, item),
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = if (item.money != null) FontWeight.SemiBold else FontWeight.Normal,
                    color = if (item.money != null) p.ink else p.ink3,
                    maxLines = 1,
                )
            }
            if (meta.isNotEmpty()) {
                Text(
                    meta.joinToString(" · "),
                    style = MaterialTheme.typography.bodyMedium,
                    color = p.ink2,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(top = 3.dp),
                )
            }
            if (due && deadline != null) {
                Text(
                    context.getString(R.string.server_next_payment) + ": " + Format.deadline(context, deadline, now),
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = if (urgency == Urgency.OVERDUE) FontWeight.SemiBold else FontWeight.Normal,
                    color = if (urgency == Urgency.OVERDUE) p.overdue else p.ink2,
                    modifier = Modifier.padding(top = 2.dp),
                )
            }
            if (!item.isOpen) {
                Text(
                    stringResource(R.string.server_off),
                    style = MaterialTheme.typography.bodyMedium,
                    color = p.ink3,
                    modifier = Modifier.padding(top = 2.dp),
                )
            }
        }
    }
}

/** Сведения о сервере в карточке. Пустые поля не показываются. */
@Composable
fun ServerBlock(item: Item, onCopyIp: (String) -> Unit, onOpenPanel: (String) -> Unit) {
    val p = LocalPalette.current
    val s = item.server ?: return
    val lines = listOf(
        R.string.server_group to s.group,
        R.string.server_hosting to s.hosting,
        R.string.server_location to s.location,
        R.string.server_specs to s.specs,
    ).filter { it.second.isNotBlank() }
    val ip = s.ip.trim()
    val panel = ServerRules.validLink(s.panel)
    if (lines.isEmpty() && ip.isEmpty() && !panel) return
    Column(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(p.surface)
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        for ((label, value) in lines) {
            Row(verticalAlignment = Alignment.Top) {
                Text(
                    stringResource(label),
                    style = MaterialTheme.typography.bodyMedium,
                    color = p.ink2,
                    modifier = Modifier.width(118.dp),
                )
                SelectionContainer(Modifier.weight(1f)) {
                    Text(value, style = MaterialTheme.typography.bodyLarge, color = p.ink)
                }
            }
        }
        if (ip.isNotEmpty()) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    stringResource(R.string.server_ip),
                    style = MaterialTheme.typography.bodyMedium,
                    color = p.ink2,
                    modifier = Modifier.width(118.dp),
                )
                SelectionContainer(Modifier.weight(1f)) {
                    Text(ip, style = MaterialTheme.typography.bodyLarge, fontFamily = FontFamily.Monospace, color = p.ink)
                }
                TextButton(onClick = { onCopyIp(ip) }) { Text(stringResource(R.string.server_copy_ip)) }
            }
        }
        if (panel) {
            OutlinedButton(onClick = { onOpenPanel(s.panel) }) { Text(stringResource(R.string.server_open_panel)) }
        }
    }
}
