package com.programulsky.forgetmenot.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.programulsky.forgetmenot.R
import com.programulsky.forgetmenot.domain.AiRules
import com.programulsky.forgetmenot.domain.AiStage
import com.programulsky.forgetmenot.domain.AiState
import com.programulsky.forgetmenot.domain.Item
import com.programulsky.forgetmenot.domain.Lists
import com.programulsky.forgetmenot.ui.Format
import com.programulsky.forgetmenot.ui.theme.LocalPalette
import java.time.Instant

/**
 * Запрос к ИИ в редакторе (этап 7): текст и модель. Поле видно, если владелец
 * сервера включил ИИ или у задачи запрос уже есть; иначе редактор такой же, как раньше.
 * Галочка «Глубокий анализ» (0.8.1) — только когда запрос уйдёт своей нейросети.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun AiEditorFields(
    state: AiState?,
    prompt: String,
    /** Выбранная модель; пусто — по умолчанию. */
    provider: String,
    /** У записи уже был запрос. */
    had: Boolean,
    /** Галочка «Глубокий анализ»; учитывается, только если модель своя. */
    deep: Boolean,
    onPrompt: (String) -> Unit,
    onProvider: (String) -> Unit,
    onDeep: (Boolean) -> Unit,
) {
    val p = LocalPalette.current
    if (state?.enabled != true && !had && prompt.isEmpty()) return
    val selected = provider.ifEmpty { null }
    val asking = prompt.isNotBlank()
    val options = AiRules.choosable(state, selected)
    val target = AiRules.target(selected, state)

    Spacer(Modifier.height(22.dp))
    Text(stringResource(R.string.field_ai), style = MaterialTheme.typography.titleSmall, color = p.ink2)
    Spacer(Modifier.height(8.dp))
    OutlinedTextField(
        value = prompt,
        onValueChange = { onPrompt(it.take(AiRules.MAX_PROMPT)) },
        placeholder = { Text(stringResource(R.string.ai_prompt_placeholder)) },
        keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
        minLines = 2,
        modifier = Modifier.fillMaxWidth(),
    )
    if (asking) {
        Spacer(Modifier.height(8.dp))
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Chip(
                stringResource(R.string.ai_model_default, AiRules.title(state, state?.defaultProvider ?: AiRules.HOME)),
                selected = selected == null,
                onClick = { onProvider("") },
            )
            for (id in options) {
                Chip(AiRules.title(state, id), selected = selected == id, onClick = { onProvider(id) })
            }
        }
        if (state?.enabled == true && options.isEmpty()) {
            Spacer(Modifier.height(6.dp))
            Text(stringResource(R.string.ai_none_ready), style = MaterialTheme.typography.bodySmall, color = p.ink2)
        }
        if (AiRules.deepAvailable(selected, state)) {
            Spacer(Modifier.height(4.dp))
            Row(
                Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(10.dp))
                    .toggleable(value = deep, role = Role.Checkbox, onValueChange = onDeep)
                    .padding(vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Checkbox(
                    checked = deep,
                    onCheckedChange = null,
                    colors = CheckboxDefaults.colors(checkedColor = p.accent, uncheckedColor = p.ink3),
                )
                Spacer(Modifier.width(12.dp))
                Text(stringResource(R.string.ai_deep), style = MaterialTheme.typography.bodyLarge, color = p.ink)
            }
            Text(stringResource(R.string.ai_deep_hint), style = MaterialTheme.typography.bodySmall, color = p.ink2)
        }
        if (AiRules.isCloud(target)) {
            Spacer(Modifier.height(6.dp))
            Text(
                stringResource(R.string.ai_cloud_note, AiRules.title(state, target)),
                style = MaterialTheme.typography.bodySmall,
                color = p.ink2,
            )
        }
    }
    Spacer(Modifier.height(6.dp))
    Text(
        stringResource(if (!asking && had) R.string.ai_cleared else R.string.ai_prompt_hint),
        style = MaterialTheme.typography.bodySmall,
        color = p.ink2,
    )
}

/** Подпись ответа в описании задачи: «Ответ ИИ (qwen4-notes, 21 дек, 18:22)». */
fun aiInsertHeading(context: android.content.Context, item: Item, state: AiState?): String? {
    val answer = item.aiResult?.answer ?: return null
    val model = answer.model.ifEmpty { AiRules.title(state, answer.provider) }
    val moment = "${Format.shortDate(context, Lists.localDate(answer.at))}, ${Format.time(answer.at)}"
    return context.getString(R.string.ai_insert_heading, model, moment)
}

/**
 * Ответ ИИ в карточке: что с запросом (в очереди, готовит, ждёт компьютер, не
 * вышло) и последний ответ — со «Спросить ещё раз», «Скопировать» и «Добавить
 * в текст задачи».
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun AiBlock(
    item: Item,
    state: AiState?,
    signedIn: Boolean,
    now: Instant,
    onAskAgain: () -> Unit,
    onCopy: (String) -> Unit,
    onInsert: () -> Unit,
) {
    val context = LocalContext.current
    val p = LocalPalette.current
    val request = item.ai ?: return
    val view = AiRules.view(item) ?: return
    val answer = view.answer
    val fallback = stringResource(R.string.ai_settings)
    val target = AiRules.title(state, view.provider ?: state?.defaultProvider).ifEmpty { fallback }
    val status = when (view.stage) {
        AiStage.UNSENT -> stringResource(if (signedIn) R.string.ai_status_unsent else R.string.ai_status_no_server)
        AiStage.QUEUED -> stringResource(R.string.ai_status_queued)
        AiStage.RUNNING -> stringResource(R.string.ai_status_running, target)
        AiStage.WAITING -> view.error ?: stringResource(R.string.ai_status_waiting, target)
        AiStage.FAILED -> view.error ?: stringResource(R.string.ai_status_failed)
        AiStage.DONE -> null
    }

    Spacer(Modifier.height(16.dp))
    Column(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(p.surface)
            .padding(16.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                stringResource(R.string.ai_answer_title),
                style = MaterialTheme.typography.titleMedium,
                color = p.ink,
                modifier = Modifier.weight(1f),
            )
            if (answer != null) {
                Text(Format.deadline(context, answer.at, now), style = MaterialTheme.typography.bodySmall, color = p.ink3)
            }
        }
        if (request.mode == AiRules.DEEP) {
            Spacer(Modifier.height(6.dp))
            Text(
                stringResource(R.string.ai_deep_label),
                style = MaterialTheme.typography.labelMedium,
                color = p.accent,
                modifier = Modifier
                    .clip(RoundedCornerShape(50))
                    .background(p.accentSoft)
                    .padding(horizontal = 9.dp, vertical = 2.dp),
            )
        }
        Spacer(Modifier.height(4.dp))
        Text(
            stringResource(R.string.ai_your_request, request.prompt),
            style = MaterialTheme.typography.bodySmall,
            color = p.ink2,
            maxLines = 3,
            overflow = TextOverflow.Ellipsis,
        )
        if (status != null) {
            Spacer(Modifier.height(10.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (view.stage == AiStage.QUEUED || view.stage == AiStage.RUNNING) {
                    Box(Modifier.size(8.dp).clip(CircleShape).background(p.accent))
                    Spacer(Modifier.width(8.dp))
                }
                Text(
                    status,
                    style = MaterialTheme.typography.bodyMedium,
                    color = if (view.stage == AiStage.FAILED) p.burning else p.ink2,
                )
            }
        }
        if (answer != null) {
            if (view.old) {
                Spacer(Modifier.height(8.dp))
                Text(stringResource(R.string.ai_answer_old), style = MaterialTheme.typography.bodySmall, color = p.ink2)
            }
            Spacer(Modifier.height(10.dp))
            SelectionContainer { MarkdownText(answer.text) }
            if (answer.finish == "length") {
                Spacer(Modifier.height(6.dp))
                Text(stringResource(R.string.ai_answer_cut), style = MaterialTheme.typography.bodySmall, color = p.ink2)
            }
            Spacer(Modifier.height(8.dp))
            Text(
                listOf(AiRules.title(state, answer.provider), answer.model).filter { it.isNotEmpty() }.distinct().joinToString(" · "),
                style = MaterialTheme.typography.bodySmall,
                color = p.ink3,
            )
        }
        val again = AiRules.canAskAgain(view) && !item.inTrash
        if (again || answer != null) {
            Spacer(Modifier.height(8.dp))
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                if (again) {
                    OutlinedButton(onClick = onAskAgain) { Text(stringResource(R.string.ai_ask_again)) }
                }
                if (answer != null) {
                    TextButton(onClick = { onCopy(answer.text) }) { Text(stringResource(R.string.ai_copy)) }
                    if (!item.inTrash) {
                        TextButton(onClick = onInsert) { Text(stringResource(R.string.ai_insert)) }
                    }
                }
            }
        }
    }
}
