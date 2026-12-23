package com.programulsky.forgetmenot.ui.components

import androidx.compose.foundation.background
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
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.programulsky.forgetmenot.R
import com.programulsky.forgetmenot.domain.Lists
import com.programulsky.forgetmenot.domain.UpdateProblem
import com.programulsky.forgetmenot.domain.UpdateRules
import com.programulsky.forgetmenot.domain.UpdateStage
import com.programulsky.forgetmenot.domain.UpdateState
import com.programulsky.forgetmenot.ui.Format
import com.programulsky.forgetmenot.ui.theme.LocalPalette
import java.util.Locale

/** Плашка «Доступно обновление» над списками (0.9.0): поставить — одной кнопкой. */
@Composable
fun UpdateBanner(state: UpdateState, onInstall: () -> Unit, onPermission: () -> Unit) {
    if (!UpdateRules.bannerVisible(state)) return
    val p = LocalPalette.current
    Column(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 6.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(p.accent.copy(alpha = 0.12f))
            .padding(start = 14.dp, end = 8.dp, top = 8.dp, bottom = 8.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(8.dp).clip(CircleShape).background(p.accent))
            Spacer(Modifier.width(12.dp))
            Text(
                updateStatusText(state),
                style = MaterialTheme.typography.bodyMedium,
                color = p.ink,
                modifier = Modifier.weight(1f).padding(vertical = 6.dp),
            )
            UpdateAction(state, onInstall, onPermission, compact = true)
        }
        if (state.stage == UpdateStage.DOWNLOADING) {
            UpdateProgress(state)
        }
        if (state.stage == UpdateStage.AVAILABLE && state.needsPermission) {
            Text(
                stringResource(R.string.update_permission_text),
                style = MaterialTheme.typography.bodySmall,
                color = p.ink2,
                modifier = Modifier.padding(start = 20.dp, end = 6.dp, bottom = 6.dp),
            )
        }
    }
}

/**
 * Блок «Обновление» в настройках → «О приложении»: что с обновлением,
 * «Проверить обновления» или «Установить».
 */
@Composable
fun UpdateSettings(state: UpdateState, onCheck: () -> Unit, onInstall: () -> Unit, onPermission: () -> Unit) {
    val p = LocalPalette.current
    val context = LocalContext.current
    val status = updateStatusText(state)
    if (status.isNotEmpty()) {
        Spacer(Modifier.height(8.dp))
        Text(
            status,
            style = MaterialTheme.typography.bodyMedium,
            color = if (state.stage == UpdateStage.ERROR) p.burning else p.ink,
        )
    }
    val notes = state.release?.notes.orEmpty()
    if (notes.isNotEmpty() && (state.stage == UpdateStage.AVAILABLE || state.failedInstall)) {
        Spacer(Modifier.height(4.dp))
        Text(stringResource(R.string.update_notes, notes), style = MaterialTheme.typography.bodySmall, color = p.ink2)
    }
    val checked = state.checkedAt
    if (state.stage == UpdateStage.LATEST && checked != null) {
        Spacer(Modifier.height(4.dp))
        Text(
            stringResource(R.string.update_checked_at, "${Format.shortDate(context, Lists.localDate(checked))}, ${Format.time(checked)}"),
            style = MaterialTheme.typography.bodySmall,
            color = p.ink2,
        )
    }
    if (state.stage == UpdateStage.DOWNLOADING) {
        UpdateProgress(state)
    }
    if (state.stage == UpdateStage.AVAILABLE && state.needsPermission) {
        Spacer(Modifier.height(4.dp))
        Text(stringResource(R.string.update_permission_text), style = MaterialTheme.typography.bodySmall, color = p.ink2)
    }
    Spacer(Modifier.height(8.dp))
    val canInstall = state.stage == UpdateStage.AVAILABLE || state.failedInstall
    if (canInstall) {
        UpdateAction(state, onInstall, onPermission, compact = false)
    } else {
        val busy = state.stage == UpdateStage.CHECKING || state.stage == UpdateStage.DOWNLOADING ||
            state.stage == UpdateStage.INSTALLING
        OutlinedButton(onClick = onCheck, enabled = !busy) { Text(stringResource(R.string.update_check)) }
    }
    Spacer(Modifier.height(6.dp))
    Text(stringResource(R.string.update_hint), style = MaterialTheme.typography.bodySmall, color = p.ink2)
}

@Composable
private fun UpdateAction(state: UpdateState, onInstall: () -> Unit, onPermission: () -> Unit, compact: Boolean) {
    when {
        state.stage == UpdateStage.AVAILABLE && state.needsPermission ->
            TextButton(onClick = onPermission) { Text(stringResource(R.string.update_permission_open)) }
        state.stage == UpdateStage.AVAILABLE ->
            Button(onClick = onInstall) { Text(stringResource(R.string.update_install)) }
        state.stage == UpdateStage.ERROR && state.failedInstall ->
            if (compact) {
                TextButton(onClick = onInstall) { Text(stringResource(R.string.update_retry)) }
            } else {
                Button(onClick = onInstall) { Text(stringResource(R.string.update_install)) }
            }
        else -> Unit
    }
}

/** Полоска скачивания: размер известен — доля, нет — пусто. */
@Composable
private fun UpdateProgress(state: UpdateState) {
    val p = LocalPalette.current
    val percent = UpdateRules.percent(state) ?: return
    Box(
        Modifier
            .fillMaxWidth()
            .padding(start = 20.dp, end = 6.dp, top = 2.dp, bottom = 8.dp)
            .height(4.dp)
            .clip(RoundedCornerShape(50))
            .background(p.accent.copy(alpha = 0.22f)),
    ) {
        Box(
            Modifier
                .fillMaxWidth(percent / 100f)
                .height(4.dp)
                .clip(RoundedCornerShape(50))
                .background(p.accent),
        )
    }
}

/** Строка о состоянии обновления — для плашки и настроек. */
@Composable
fun updateStatusText(state: UpdateState): String = when (state.stage) {
    UpdateStage.IDLE -> ""
    UpdateStage.CHECKING -> stringResource(R.string.update_checking)
    UpdateStage.LATEST -> stringResource(R.string.update_latest)
    UpdateStage.AVAILABLE -> stringResource(R.string.update_available, state.release?.version.orEmpty())
    UpdateStage.DOWNLOADING -> stringResource(R.string.update_downloading, downloaded(state))
    UpdateStage.INSTALLING -> stringResource(R.string.update_installing)
    UpdateStage.ERROR -> {
        val reason = stringResource(updateReason(state.problem))
        if (state.failedInstall) {
            stringResource(R.string.update_failed, reason)
        } else {
            stringResource(R.string.update_check_failed, reason)
        }
    }
}

/** «45 %», а если размер неизвестен — «12,3 МБ». */
private fun downloaded(state: UpdateState): String {
    val percent = UpdateRules.percent(state)
    if (percent != null) return "$percent %"
    val ru = Locale.getDefault().language == "ru"
    val mb = String.format(Locale.getDefault(), "%.1f", state.received / 1024.0 / 1024.0)
    return if (ru) "$mb МБ" else "$mb MB"
}

private fun updateReason(problem: UpdateProblem?): Int = when (problem) {
    UpdateProblem.SIGNED_OUT -> R.string.update_err_signed_out
    UpdateProblem.NEEDS_LOGIN -> R.string.update_err_needs_login
    UpdateProblem.OFFLINE -> R.string.update_err_offline
    UpdateProblem.SERVER_OLD -> R.string.update_err_server_old
    UpdateProblem.SERVER -> R.string.update_err_server
    UpdateProblem.FOREIGN -> R.string.update_err_foreign
    UpdateProblem.DOWNLOAD -> R.string.update_err_download
    UpdateProblem.CHECKSUM -> R.string.update_err_download
    UpdateProblem.PACKAGE -> R.string.update_err_package
    UpdateProblem.SPACE -> R.string.update_err_space
    UpdateProblem.DECLINED -> R.string.update_err_declined
    UpdateProblem.INSTALL -> R.string.update_err_install
    UpdateProblem.UNKNOWN, null -> R.string.update_err_unknown
}
