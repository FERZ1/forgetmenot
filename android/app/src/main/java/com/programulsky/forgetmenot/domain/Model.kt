package com.programulsky.forgetmenot.domain

import java.time.Instant
import java.time.ZoneId

/**
 * Предметная модель клиента. Файлы пакета domain не зависят от Android:
 * это та же логика, что на сервере (server/fmn/urgency.py, reminders.py),
 * и проверяется она обычными юнит-тестами без телефона.
 */
object AppTime {
    /** Часовой пояс всех сроков — Москва, решение из спецификации. */
    val ZONE: ZoneId = ZoneId.of("Europe/Moscow")
}

/** Значения совпадают с полем status на сервере. */
enum class Status(val wire: String) {
    PLANNED("planned"),
    ACTIVE("active"),
    DONE("done"),
    CANCELLED("cancelled");

    val isOpen: Boolean get() = this == PLANNED || this == ACTIVE

    companion object {
        fun fromWire(value: String): Status = entries.firstOrNull { it.wire == value } ?: PLANNED
    }
}

/** Значения совпадают с полем priority на сервере. */
enum class Priority(val wire: String) {
    LOW("low"),
    NORMAL("normal"),
    HIGH("high"),
    CRITICAL("critical");

    companion object {
        fun fromWire(value: String): Priority = entries.firstOrNull { it.wire == value } ?: NORMAL
    }
}

/** Пункт чек-листа: текст и отметка. Срока и напоминаний у пунктов нет — они у задачи. */
data class ChecklistEntry(
    val id: String,
    val text: String,
    val done: Boolean = false,
    val position: Int = 0,
)

/** Описание вложения. Сам файл лежит отдельно; на сервере — зашифрованным. */
data class Attachment(
    val id: String,
    val name: String,
    val mime: String,
    val size: Long,
    val sha256: String,
    val createdAt: Instant,
    /** Загружено ли содержимое на сервер — со слов сервера. */
    val uploaded: Boolean = false,
)

/** Категория — верхний уровень, с цветом «#RRGGBB». Запись может быть в нескольких. */
data class Category(
    val id: String,
    val name: String,
    val color: String,
    val position: Int,
)

/**
 * Заметка и задача — одна сущность: пустой срок означает заметку.
 *
 * [snoozeAt] живёт только на устройстве: это момент повторного звонка после
 * «отложить 10/30/60 минут», сам срок при этом не меняется.
 *
 * Категории, теги, чек-лист и вложения — содержимое этапа 4 (domain/Content.kt),
 * повтор и история его разов — этапа 5 (domain/Repeat.kt), сумма и способ
 * напоминания — этапа 6 (domain/Money.kt), запрос к ИИ и ответ на него — этапа 7
 * (domain/Ai.kt). Ответ ([aiResult]) пишет только сервер. [server] — сведения о
 * сервере (этап 8, domain/Servers.kt): запись-сервер — платёж с карточкой.
 * [pinned] — закреплена наверху списков (0.10.0) на всех устройствах.
 */
data class Item(
    val id: String,
    val title: String,
    val body: String = "",
    val deadlineAt: Instant? = null,
    val status: Status = Status.PLANNED,
    val priority: Priority = Priority.NORMAL,
    val reminders: List<Int> = emptyList(),
    val createdAt: Instant,
    val updatedAt: Instant = createdAt,
    val completedAt: Instant? = null,
    val deletedAt: Instant? = null,
    val snoozeAt: Instant? = null,
    val categoryIds: List<String> = emptyList(),
    val tags: List<String> = emptyList(),
    val checklist: List<ChecklistEntry> = emptyList(),
    val attachments: List<Attachment> = emptyList(),
    val repeat: Repeat? = null,
    val history: List<HistoryEntry> = emptyList(),
    val money: Money? = null,
    val alert: Alert = Alert.RING,
    val ai: AiRequest? = null,
    val aiResult: AiResult? = null,
    val server: ServerInfo? = null,
    val pinned: Boolean = false,
) {
    val isNote: Boolean get() = deadlineAt == null
    val inTrash: Boolean get() = deletedAt != null
    val isOpen: Boolean get() = deletedAt == null && status.isOpen

    companion object {
        const val MAX_TITLE = 500
        const val MAX_BODY = 100_000
    }
}
