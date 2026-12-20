package com.programulsky.forgetmenot.domain

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/**
 * Сумма записи (этап 6). Платёж — открытая запись с суммой и сроком, трата —
 * выполненная запись с суммой. [amount] — в копейках (центах). [of] — у траты,
 * записанной кнопкой «Оплачено»: id платежа, за который она.
 */
data class Money(
    val amount: Long,
    val currency: String = "RUB",
    val category: String = "other",
    val of: String? = null,
)

/** Как напоминать на телефоне: звонком или уведомлением без звонка. */
enum class Alert(val wire: String) {
    RING("ring"),
    QUIET("quiet"),
    ;

    companion object {
        fun fromWire(value: String?): Alert = if (value == "quiet") QUIET else RING
    }
}

/** Итоги по валютам: «590 ₽ + 20 $». */
typealias Totals = Map<String, Long>

/**
 * Платежи и траты — то же, что умел платёжный бот: разбор суммы, итоги месяца,
 * «в месяц ≈». Те же правила — в программе для Windows (src/lib/money.ts).
 */
object MoneyRules {
    const val MAX_AMOUNT = 10_000_000_000L
    val CURRENCIES = listOf("RUB", "USD", "EUR")
    val CATEGORIES = listOf("sub", "server", "domain", "telecom", "service", "home", "other")
    val EMOJI = mapOf(
        "sub" to "📺", "server" to "🖥", "domain" to "🌐", "telecom" to "📱",
        "service" to "🛠", "home" to "🏠", "other" to "📦",
    )
    private val SIGN = mapOf("RUB" to "₽", "USD" to "$", "EUR" to "€")

    /** Напоминания о платеже — как в боте: за 3 дня, за день и в день. */
    val PAYMENT_OFFSETS = listOf(3 * 1440, 1440, 0)

    /** Варианты в редакторе для платежа: за неделю, за 3 дня, за день, в день. */
    val PAYMENT_CHOICES = listOf(7 * 1440, 3 * 1440, 1440, 0)
    const val UPCOMING_DAYS = 30L

    private val NUMBER = Regex("""\d[\d ]*(?:[.,]\d{1,2})?""")
    private val NEGATIVE = Regex("""^[^\d]*[-−–]\s*\d""")

    /** Неизвестная валюта или статья — рубли и «Другое»; сумма вне пределов — суммы нет. */
    fun clean(money: Money?): Money? {
        if (money == null || money.amount !in 1..MAX_AMOUNT) return null
        return Money(
            amount = money.amount,
            currency = if (money.currency in CURRENCIES) money.currency else "RUB",
            category = if (money.category in CATEGORIES) money.category else "other",
            of = money.of?.takeIf { it.isNotEmpty() },
        )
    }

    /** «899», «1 290,50», «$5.99», «10 евро» → сумма в копейках и валюта. Как в боте (utils.parse_amount). */
    fun parse(text: String): Pair<Long, String>? {
        val s = text.trim().lowercase().replace('\u00a0', ' ')
        if (s.isEmpty() || NEGATIVE.containsMatchIn(s)) return null
        val currency = when {
            "$" in s || "usd" in s || "долл" in s -> "USD"
            "€" in s || "eur" in s || "евро" in s -> "EUR"
            else -> "RUB"
        }
        val match = NUMBER.find(s) ?: return null
        val value = match.value.replace(" ", "").replace(',', '.').toBigDecimalOrNull() ?: return null
        val cents = value.movePointRight(2).setScale(0, java.math.RoundingMode.HALF_UP).toLong()
        if (cents <= 0 || cents > MAX_AMOUNT) return null
        return cents to currency
    }

    /** Сумма для поля ввода: «1290,50», «590». */
    fun input(amount: Long): String {
        val frac = amount % 100
        return if (frac == 0L) "${amount / 100}" else "${amount / 100},${frac.toString().padStart(2, '0')}"
    }

    fun sign(currency: String): String = SIGN[currency] ?: currency

    /** «1 290,50 ₽» — как в боте. */
    fun format(amount: Long, currency: String = "RUB"): String {
        val whole = Math.abs(amount) / 100
        val frac = Math.abs(amount) % 100
        val grouped = whole.toString().reversed().chunked(3).joinToString("\u00a0").reversed()
        val text = if (frac != 0L) "$grouped,${frac.toString().padStart(2, '0')}" else grouped
        return "${if (amount < 0) "−" else ""}$text\u00a0${SIGN[currency] ?: currency}"
    }

    fun format(money: Money): String = format(money.amount, money.currency)

    /** «1 290 ₽ + 5,99 $». */
    fun formatTotals(totals: Totals): String {
        val parts = totals.keys.sorted().filter { (totals[it] ?: 0L) != 0L }.map { format(totals[it] ?: 0L, it) }
        return if (parts.isEmpty()) format(0) else parts.joinToString(" + ")
    }

    fun add(totals: Totals, amount: Long, currency: String): Totals =
        totals + (currency to ((totals[currency] ?: 0L) + amount))

    fun isPayment(item: Item): Boolean = item.money != null && item.isOpen && item.deadlineAt != null
    fun isExpense(item: Item): Boolean = item.money != null && item.deletedAt == null && item.status == Status.DONE

    /** Сколько регулярный платёж стоит в месяц: неделя — ×52/12, год — /12, шаг «раз в N» — делит. */
    fun monthlyEquivalent(amount: Long, repeat: Repeat?): Long {
        if (repeat == null) return 0
        val every = repeat.every.coerceAtLeast(1)
        val value = when (repeat.freq) {
            Freq.DAY -> amount * 365.0 / 12 / every
            Freq.WEEK -> amount * 52.0 * repeat.days.size.coerceAtLeast(1) / 12 / every
            Freq.MONTH -> amount.toDouble() / every
            Freq.YEAR -> amount / 12.0 / every
        }
        return Math.round(value)
    }

    data class Overview(
        val overdue: List<Item>,
        val soon: List<Item>,
        val later: List<Item>,
        val overdueTotal: Totals,
        val soonTotal: Totals,
        /** Регулярно в месяц ≈. */
        val monthly: Totals,
    )

    private fun day(moment: Instant, zone: ZoneId): LocalDate = moment.atZone(zone).toLocalDate()

    /** Экран «Платежи»: просроченные, ближайшие 30 дней с итогом, остальные. */
    fun overview(items: List<Item>, now: Instant, zone: ZoneId = AppTime.ZONE): Overview {
        val today = day(now, zone)
        val overdue = ArrayList<Item>()
        val soon = ArrayList<Item>()
        val later = ArrayList<Item>()
        var overdueTotal: Totals = emptyMap()
        var soonTotal: Totals = emptyMap()
        var monthly: Totals = emptyMap()
        for (p in items.filter(::isPayment).sortedBy { it.deadlineAt }) {
            val money = p.money ?: continue
            val due = day(p.deadlineAt ?: continue, zone)
            when {
                due.isBefore(today) -> {
                    overdue += p
                    overdueTotal = add(overdueTotal, money.amount, money.currency)
                }
                due.isBefore(today.plusDays(UPCOMING_DAYS)) -> {
                    soon += p
                    soonTotal = add(soonTotal, money.amount, money.currency)
                }
                else -> later += p
            }
            val perMonth = monthlyEquivalent(money.amount, p.repeat)
            if (perMonth != 0L) monthly = add(monthly, perMonth, money.currency)
        }
        return Overview(overdue, soon, later, overdueTotal, soonTotal, monthly)
    }

    data class MonthStats(
        val spent: Totals,
        val byCategory: List<Pair<String, Totals>>,
        /** Осталось оплатить до конца месяца — с этого дня. */
        val left: Totals,
        val previous: Totals,
    )

    /**
     * Итоги месяца, как «📊 Итоги» в боте. Следующие разы повторяющихся платежей
     * до конца месяца считаются по их правилу (RepeatRules).
     */
    fun monthStats(items: List<Item>, now: Instant, zone: ZoneId = AppTime.ZONE): MonthStats {
        val today = day(now, zone)
        val start = today.withDayOfMonth(1)
        val end = start.plusMonths(1)
        val previousStart = start.minusMonths(1)
        var spent: Totals = emptyMap()
        var previous: Totals = emptyMap()
        val byCategory = LinkedHashMap<String, Totals>()
        for (e in items.filter(::isExpense)) {
            val money = e.money ?: continue
            val d = day(e.completedAt ?: e.updatedAt, zone)
            if (!d.isBefore(start) && d.isBefore(end)) {
                spent = add(spent, money.amount, money.currency)
                byCategory[money.category] = add(byCategory[money.category] ?: emptyMap(), money.amount, money.currency)
            } else if (!d.isBefore(previousStart) && d.isBefore(start)) {
                previous = add(previous, money.amount, money.currency)
            }
        }
        var left: Totals = emptyMap()
        val monthEnd = end.atStartOfDay(zone).toInstant()
        for (p in items.filter(::isPayment)) {
            val money = p.money ?: continue
            val deadline = p.deadlineAt ?: continue
            if (!day(deadline, zone).isBefore(today) && day(deadline, zone).isBefore(end)) {
                left = add(left, money.amount, money.currency)
            }
            val rule = p.repeat ?: continue
            var next = RepeatRules.nextAfter(rule, deadline)
            var guard = 0
            while (next.isBefore(monthEnd) && guard < 400) {
                if (!day(next, zone).isBefore(today)) left = add(left, money.amount, money.currency)
                next = RepeatRules.nextAfter(rule, next)
                guard++
            }
        }
        val order = CATEGORIES
        return MonthStats(spent, byCategory.entries.sortedBy { order.indexOf(it.key) }.map { it.key to it.value }, left, previous)
    }

    /** Траты — новые сверху. */
    fun expenses(items: List<Item>): List<Item> =
        items.filter(::isExpense).sortedByDescending { it.completedAt ?: it.updatedAt }

    /** Оплаты одного платежа — для его карточки. */
    fun paidFor(items: List<Item>, paymentId: String): List<Item> = expenses(items).filter { it.money?.of == paymentId }
}
