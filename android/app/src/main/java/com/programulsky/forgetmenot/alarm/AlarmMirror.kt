package com.programulsky.forgetmenot.alarm

import android.annotation.SuppressLint
import android.content.Context
import android.content.SharedPreferences
import com.programulsky.forgetmenot.domain.Fire
import com.programulsky.forgetmenot.domain.FireKind
import java.time.Instant

/**
 * Копия расписания звонков в хранилище, доступном до первой разблокировки.
 *
 * После перезагрузки система стирает все будильники, а база задач закрыта,
 * пока человек не введёт PIN. Samsung умеет перезагружаться сам ночью — без
 * этой копии утренний звонок не прозвучал бы до разблокировки. Здесь только
 * время, вид срабатывания и срок, без заголовков и текста задач.
 */
class AlarmMirror(context: Context) {
    data class Entry(val itemId: String, val deadlineAt: Long?, val fires: List<Fire>)

    private val prefs = context.createDeviceProtectedStorageContext()
        .getSharedPreferences("alarm_mirror", Context.MODE_PRIVATE)

    @Synchronized
    fun put(entry: Entry) {
        write { putString(KEY_ALARM + entry.itemId, encode(entry)) }
    }

    @Synchronized
    fun delete(itemId: String) {
        write { remove(KEY_ALARM + itemId) }
    }

    @Synchronized
    fun get(itemId: String): Entry? = prefs.getString(KEY_ALARM + itemId, null)?.let { decode(itemId, it) }

    @Synchronized
    fun all(): List<Entry> = prefs.all.entries
        .filter { it.key.startsWith(KEY_ALARM) }
        .mapNotNull { (key, value) -> (value as? String)?.let { decode(key.removePrefix(KEY_ALARM), it) } }

    /** Момент последнего прозвеневшего срабатывания задачи — чтобы не звонить дважды. */
    @Synchronized
    fun lastFired(itemId: String): Long = prefs.getLong(KEY_FIRED + itemId, 0L)

    @Synchronized
    fun markFired(itemId: String, at: Long) {
        if (at > lastFired(itemId)) write { putLong(KEY_FIRED + itemId, at) }
    }

    /** Отметки о прозвеневшем не нужны дольше пары суток. */
    @Synchronized
    fun pruneFired(olderThan: Long) {
        val stale = prefs.all.entries.filter { it.key.startsWith(KEY_FIRED) && ((it.value as? Long) ?: 0L) < olderThan }
        if (stale.isNotEmpty()) write { stale.forEach { remove(it.key) } }
    }

    // Запись синхронная: телефон могут перезагрузить сразу после постановки будильника.
    @SuppressLint("ApplySharedPref")
    private inline fun write(block: SharedPreferences.Editor.() -> Unit) {
        val editor = prefs.edit()
        editor.block()
        editor.commit()
    }

    private fun encode(entry: Entry): String = buildString {
        append(entry.deadlineAt ?: 0L)
        for (f in entry.fires) {
            append(';').append(f.at.toEpochMilli()).append(':').append(f.offsetMin)
                .append(':').append(f.kind.name).append(':').append(if (f.silent) 1 else 0)
        }
    }

    private fun decode(itemId: String, raw: String): Entry? = runCatching {
        val parts = raw.split(';')
        val deadline = parts.first().toLong().takeIf { it > 0 }
        val fires = parts.drop(1).filter { it.isNotBlank() }.map { part ->
            val (at, offset, kind, silent) = part.split(':')
            Fire(Instant.ofEpochMilli(at.toLong()), offset.toInt(), FireKind.valueOf(kind), silent == "1")
        }
        Entry(itemId, deadline, fires)
    }.getOrNull()

    private companion object {
        const val KEY_ALARM = "a:"
        const val KEY_FIRED = "f:"
    }
}
