package com.programulsky.forgetmenot.domain

import java.text.Collator
import java.util.Locale

/**
 * Сведения о сервере (этап 8). Запись-сервер — платёж с карточкой: сумма,
 * срок, повтор и напоминания — обычные, а здесь — для чего он, где и какой.
 * Пустая строка — «не указано». Пустые сведения — всё равно сервер; null у
 * записи — не сервер.
 */
data class ServerInfo(
    val group: String = "",
    val hosting: String = "",
    val location: String = "",
    val ip: String = "",
    val specs: String = "",
    val panel: String = "",
) {
    fun field(field: ServerField): String = when (field) {
        ServerField.GROUP -> group
        ServerField.HOSTING -> hosting
        ServerField.LOCATION -> location
        ServerField.IP -> ip
        ServerField.SPECS -> specs
        ServerField.PANEL -> panel
    }
}

enum class ServerField { GROUP, HOSTING, LOCATION, IP, SPECS, PANEL }

/** Как разложить серверы: по назначению, по хостингу, по стране. */
enum class ServerGrouping(val first: ServerField, val second: ServerField, val rowField: ServerField) {
    /** Назначение → хостинг; в строке — страна. */
    GROUP(ServerField.GROUP, ServerField.HOSTING, ServerField.LOCATION),

    /** Хостинг → страна; в строке — назначение. */
    HOSTING(ServerField.HOSTING, ServerField.LOCATION, ServerField.GROUP),

    /** Страна → хостинг; в строке — назначение. */
    LOCATION(ServerField.LOCATION, ServerField.HOSTING, ServerField.GROUP),
}

/** Период оплаты сервера — то, что выбирают в его редакторе. */
enum class Period(val freq: Freq, val every: Int) {
    MONTH(Freq.MONTH, 1),
    QUARTER(Freq.MONTH, 3),
    HALF(Freq.MONTH, 6),
    YEAR(Freq.YEAR, 1),
}

data class ServerSubgroup(
    val key: String,
    /** Как пишут чаще всего; пусто — «не указано». */
    val title: String,
    val servers: List<Item>,
    val monthly: Totals,
)

data class ServerGroup(
    val key: String,
    val title: String,
    val servers: List<Item>,
    val monthly: Totals,
    val subgroups: List<ServerSubgroup>,
)

data class ServersView(
    val groups: List<ServerGroup>,
    /** Отключённые — отдельно, внизу. */
    val inactive: List<Item>,
    val monthly: Totals,
    val count: Int,
)

/**
 * Правила раздела «Серверы». Те же — у компьютера (windows/src/lib/servers.ts),
 * пороги и чистка — как на сервере (server/fmn/schemas.py, ServerInfo).
 */
object ServerRules {
    const val MAX_NAME = 60
    const val MAX_LINE = 300
    const val MAX_LINK = 500

    val EMPTY = ServerInfo()

    fun isServer(item: Item): Boolean = item.server != null && item.deletedAt == null

    /** Сервер в работе; отключённый — отменённый или закрытый. */
    fun isActive(item: Item): Boolean = isServer(item) && item.isOpen

    /** Показывать ли раздел: включён в настройках или серверы уже есть (заведены на другом устройстве). */
    fun visible(enabled: Boolean, items: List<Item>): Boolean = enabled || items.any(::isServer)

    /**
     * Ссылка на панель хостинга: http(s) из видимых знаков ASCII. Строже сервера —
     * он отверг бы весь обмен из-за одной неподходящей ссылки.
     */
    fun validLink(link: String): Boolean {
        val l = link.trim()
        val lower = l.lowercase(Locale.ROOT)
        return (lower.startsWith("https://") || lower.startsWith("http://")) &&
            l.length in 10..MAX_LINK &&
            l.all { it.code in 0x21..0x7e }
    }

    /** Строки — одной строкой и не длиннее порогов, ссылка — только подходящая. */
    fun clean(info: ServerInfo): ServerInfo = ServerInfo(
        group = ContentRules.cleanLine(info.group, MAX_NAME),
        hosting = ContentRules.cleanLine(info.hosting, MAX_NAME),
        location = ContentRules.cleanLine(info.location, MAX_NAME),
        ip = ContentRules.cleanLine(info.ip, MAX_LINE),
        specs = ContentRules.cleanLine(info.specs, MAX_LINE),
        panel = if (validLink(info.panel)) info.panel.trim() else "",
    )

    fun periodOf(repeat: Repeat?): Period? = when {
        repeat == null -> null
        else -> Period.entries.firstOrNull { it.freq == repeat.freq && it.every == repeat.every }
    }

    /** Повтор есть, но не из четырёх периодов (раз в 2 месяца, по неделям) — «другой». */
    fun isCustom(repeat: Repeat?): Boolean = repeat != null && periodOf(repeat) == null

    /** Сколько сервер стоит в месяц: оплата, приведённая к месяцу; без оплаты или отключён — ничего. */
    fun monthly(item: Item): Totals = sum(listOf(item))

    private fun sum(items: List<Item>): Totals {
        var totals: Totals = emptyMap()
        for (i in items) {
            val money = i.money ?: continue
            if (!isActive(i)) continue
            val amount = MoneyRules.monthlyEquivalent(money.amount, i.repeat)
            if (amount != 0L) totals = MoneyRules.add(totals, amount, money.currency)
        }
        return totals
    }

    fun hasTotals(totals: Totals): Boolean = totals.values.any { it != 0L }

    /**
     * Названия по-человечески, как у компьютера (localeCompare по-русски с
     * числами): без учёта регистра, NL-2 раньше NL-10. Своё сравнение на каждую
     * сортировку — Collator не любит, когда им пользуются из двух потоков сразу.
     */
    fun naturalOrder(): Comparator<String> {
        val collator = Collator.getInstance(Locale.forLanguageTag("ru")).apply { strength = Collator.PRIMARY }
        val chunk = Regex("[0-9]+|[^0-9]+")
        return Comparator { a, b ->
            val x = chunk.findAll(a).map { it.value }.toList()
            val y = chunk.findAll(b).map { it.value }.toList()
            for (i in 0 until minOf(x.size, y.size)) {
                val p = x[i]
                val q = y[i]
                val c = if (p[0] in '0'..'9' && q[0] in '0'..'9') {
                    val pt = p.trimStart('0')
                    val qt = q.trimStart('0')
                    if (pt.length != qt.length) pt.length - qt.length else pt.compareTo(qt)
                } else {
                    collator.compare(p, q)
                }
                if (c != 0) return@Comparator c
            }
            x.size - y.size
        }
    }

    private fun byTitle(): Comparator<Item> = compareBy<Item, String>(naturalOrder()) { it.title }.thenBy { it.id }

    /** Как подписать группу: самое частое написание, при равенстве — с заглавной буквы. */
    private fun titleOf(values: List<String>): String {
        val counts = values.groupingBy { it }.eachCount()
        fun upper(v: String) = if (v.isNotEmpty() && v[0].isUpperCase()) 0 else 1
        return counts.entries
            .sortedWith(compareByDescending<Map.Entry<String, Int>> { it.value }.thenBy { upper(it.key) }.thenBy { it.key })
            .first().key
    }

    private fun split(servers: List<Item>, field: ServerField): List<ServerSubgroup> =
        servers.groupBy { Search.fold(it.server!!.field(field).trim()) }
            .map { (key, list) ->
                ServerSubgroup(
                    key = key,
                    title = titleOf(list.map { it.server!!.field(field).trim() }),
                    servers = list.sortedWith(byTitle()),
                    monthly = sum(list),
                )
            }
            // Пустое — в конце, остальное по алфавиту без учёта регистра.
            .sortedWith(compareBy<ServerSubgroup> { if (it.key.isEmpty()) 1 else 0 }.thenBy(naturalOrder()) { it.title })

    /** Раздел «Серверы»: группы двух уровней с суммами в месяц и отключённые отдельно. */
    fun view(items: List<Item>, by: ServerGrouping): ServersView {
        val active = items.filter(::isActive)
        val groups = split(active, by.first).map {
            ServerGroup(it.key, it.title, it.servers, it.monthly, split(it.servers, by.second))
        }
        return ServersView(
            groups = groups,
            inactive = items.filter { isServer(it) && !it.isOpen }.sortedWith(byTitle()),
            monthly = sum(active),
            count = active.size,
        )
    }

    /** Что уже вписано в поле у других серверов — подсказки при вводе: частое сначала. */
    fun knownValues(items: List<Item>, field: ServerField): List<String> {
        val seen = LinkedHashMap<String, Pair<String, Int>>()
        for (i in items) {
            if (!isServer(i)) continue
            val value = i.server!!.field(field).trim()
            if (value.isEmpty()) continue
            val key = Search.fold(value)
            val entry = seen[key]
            seen[key] = if (entry == null) value to 1 else entry.first to entry.second + 1
        }
        return seen.values.sortedWith(compareByDescending<Pair<String, Int>> { it.second }.thenBy { it.first }).map { it.first }
    }

    /** Первый адрес из поля IP — его и копирует кнопка. */
    fun firstIp(ip: String): String = ip.trim().split(Regex("[\\s,;]+")).firstOrNull().orEmpty()
}
