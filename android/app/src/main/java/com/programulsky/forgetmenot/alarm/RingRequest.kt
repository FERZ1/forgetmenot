package com.programulsky.forgetmenot.alarm

import android.content.Intent
import android.net.Uri
import com.programulsky.forgetmenot.domain.FireKind
import com.programulsky.forgetmenot.domain.Priority

/**
 * Всё, что нужно звонку и окну напоминания. Передаётся в Intent целиком,
 * потому что до первой разблокировки ни служба, ни окно не могут открыть базу.
 *
 * [title] пуст, если телефон ещё не разблокировали после перезагрузки:
 * заголовок задачи живёт только в зашифрованной системой базе.
 */
data class RingRequest(
    val itemId: String,
    val title: String?,
    val deadlineAt: Long?,
    val offsetMin: Int,
    val kind: FireKind,
    val priority: Priority,
    val firedAt: Long,
) {
    val isTest: Boolean get() = itemId == TEST_ID
    val isDeadlineOrSnooze: Boolean get() = kind != FireKind.REMINDER

    fun writeTo(intent: Intent): Intent = intent
        .setData(itemUri(itemId))
        .putExtra(EXTRA_ITEM_ID, itemId)
        .putExtra(EXTRA_TITLE, title)
        .putExtra(EXTRA_DEADLINE, deadlineAt ?: 0L)
        .putExtra(EXTRA_OFFSET, offsetMin)
        .putExtra(EXTRA_KIND, kind.name)
        .putExtra(EXTRA_PRIORITY, priority.wire)
        .putExtra(EXTRA_FIRED_AT, firedAt)

    companion object {
        const val TEST_ID = "test"

        private const val EXTRA_ITEM_ID = "fmn.ring.item"
        private const val EXTRA_TITLE = "fmn.ring.title"
        private const val EXTRA_DEADLINE = "fmn.ring.deadline"
        private const val EXTRA_OFFSET = "fmn.ring.offset"
        private const val EXTRA_KIND = "fmn.ring.kind"
        private const val EXTRA_PRIORITY = "fmn.ring.priority"
        private const val EXTRA_FIRED_AT = "fmn.ring.fired_at"

        fun readFrom(intent: Intent?): RingRequest? {
            if (intent == null) return null
            val itemId = intent.getStringExtra(EXTRA_ITEM_ID) ?: return null
            val kind = intent.getStringExtra(EXTRA_KIND)?.let { name -> FireKind.entries.firstOrNull { it.name == name } }
                ?: return null
            return RingRequest(
                itemId = itemId,
                title = intent.getStringExtra(EXTRA_TITLE),
                deadlineAt = intent.getLongExtra(EXTRA_DEADLINE, 0L).takeIf { it > 0 },
                offsetMin = intent.getIntExtra(EXTRA_OFFSET, 0),
                kind = kind,
                priority = Priority.fromWire(intent.getStringExtra(EXTRA_PRIORITY).orEmpty()),
                firedAt = intent.getLongExtra(EXTRA_FIRED_AT, System.currentTimeMillis()),
            )
        }
    }
}

/** Адреса и ключи, общие для будильников, уведомлений и окон. */
object Intents {
    const val ACTION_FIRE = "com.programulsky.forgetmenot.action.FIRE"
    const val ACTION_DONE = "com.programulsky.forgetmenot.action.DONE"
    const val ACTION_SNOOZE = "com.programulsky.forgetmenot.action.SNOOZE"
    const val ACTION_DISMISS = "com.programulsky.forgetmenot.action.DISMISS"
    const val ACTION_RING = "com.programulsky.forgetmenot.action.RING"
    const val ACTION_ADVANCE = "com.programulsky.forgetmenot.action.ADVANCE"

    const val EXTRA_AT = "fmn.fire.at"
    const val EXTRA_MINUTES = "fmn.snooze.minutes"
    const val EXTRA_OPEN_ITEM = "fmn.open.item"

    fun itemIdOf(intent: Intent?): String? = intent?.data?.lastPathSegment
}

/** У каждой задачи свой адрес: по нему система отличает её будильник и уведомления от чужих. */
fun itemUri(itemId: String): Uri = Uri.Builder().scheme("forgetmenot").authority("item").appendPath(itemId).build()
