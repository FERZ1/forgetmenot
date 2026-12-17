package com.programulsky.forgetmenot.alarm

import android.annotation.SuppressLint
import android.content.Context

/**
 * Действия, нажатые на звонке до первой разблокировки после перезагрузки.
 * База тогда закрыта, поэтому «сделал» и «отложить» записываются сюда
 * и применяются к задачам, как только человек разблокирует телефон.
 */
class PendingQueue(context: Context) {
    sealed interface Action {
        val itemId: String

        data class Done(override val itemId: String, val at: Long) : Action
        data class Snooze(override val itemId: String, val until: Long) : Action
    }

    private val prefs = context.createDeviceProtectedStorageContext()
        .getSharedPreferences("pending_actions", Context.MODE_PRIVATE)

    @SuppressLint("ApplySharedPref")
    @Synchronized
    fun add(action: Action) {
        val line = when (action) {
            is Action.Done -> "done|${action.itemId}|${action.at}"
            is Action.Snooze -> "snooze|${action.itemId}|${action.until}"
        }
        val current = prefs.getString(KEY, "").orEmpty()
        val next = if (current.isEmpty()) line else current + "\n" + line
        prefs.edit().putString(KEY, next).commit()
    }

    /** Забрать всё накопленное по порядку и очистить очередь. */
    @SuppressLint("ApplySharedPref")
    @Synchronized
    fun drain(): List<Action> {
        val raw = prefs.getString(KEY, "").orEmpty()
        if (raw.isEmpty()) return emptyList()
        prefs.edit().remove(KEY).commit()
        return raw.lines().mapNotNull { line ->
            val parts = line.split('|')
            if (parts.size != 3) return@mapNotNull null
            val value = parts[2].toLongOrNull() ?: return@mapNotNull null
            when (parts[0]) {
                "done" -> Action.Done(parts[1], value)
                "snooze" -> Action.Snooze(parts[1], value)
                else -> null
            }
        }
    }

    private companion object {
        const val KEY = "queue"
    }
}
