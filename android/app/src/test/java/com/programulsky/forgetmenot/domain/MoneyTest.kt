package com.programulsky.forgetmenot.domain

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.Instant
import java.time.LocalDateTime

/** Те же случаи, что у компьютера (windows/src/lib/money.test.ts) и платёжного бота (utils.py). */
class MoneyTest {
    private fun msk(text: String): Instant = LocalDateTime.parse(text).atZone(AppTime.ZONE).toInstant()

    private val now = msk("2026-12-21T12:00") // понедельник

    private fun rec(id: String, deadline: String? = null, money: Money? = null, status: Status = Status.PLANNED,
                    completed: String? = null, repeat: Repeat? = null, deleted: Boolean = false) = Item(
        id = id,
        title = id,
        deadlineAt = deadline?.let(::msk),
        status = status,
        createdAt = now.minusSeconds(40 * 86_400L),
        completedAt = completed?.let(::msk),
        deletedAt = if (deleted) now else null,
        money = money,
        repeat = repeat,
    )

    private fun rub(amount: Long, category: String = "other", of: String? = null) = Money(amount, "RUB", category, of)

    @Test
    fun amountsAreReadLikeInTheBot() {
        assertEquals(89900L to "RUB", MoneyRules.parse("899"))
        assertEquals(129050L to "RUB", MoneyRules.parse("1 290,50"))
        assertEquals(599L to "USD", MoneyRules.parse("$5.99"))
        assertEquals(1000L to "EUR", MoneyRules.parse("10 евро"))
        for (bad in listOf("", "-500", "0", "99999999999", "много")) assertNull(bad, MoneyRules.parse(bad))
    }

    @Test
    fun amountsAreWrittenLikeInTheBot() {
        assertEquals("590\u00a0₽", MoneyRules.format(59000))
        assertEquals("1\u00a0290,50\u00a0₽", MoneyRules.format(129050))
        assertEquals("590\u00a0₽ + 5,99\u00a0$", MoneyRules.formatTotals(mapOf("RUB" to 59000L, "USD" to 599L)))
        assertEquals("0\u00a0₽", MoneyRules.formatTotals(emptyMap()))
        assertEquals("1290,50", MoneyRules.input(129050))
        assertEquals("590", MoneyRules.input(59000))
    }

    @Test
    fun monthlyEquivalent() {
        assertEquals(100L, MoneyRules.monthlyEquivalent(1200, Repeat(Freq.YEAR, 1, emptyList(), now)))
        assertEquals(5200L, MoneyRules.monthlyEquivalent(1200, Repeat(Freq.WEEK, 1, listOf(1), now)))
        assertEquals(400L, MoneyRules.monthlyEquivalent(1200, Repeat(Freq.MONTH, 3, emptyList(), now)))
        assertEquals(0L, MoneyRules.monthlyEquivalent(1200, null))
    }

    @Test
    fun strangeCurrencyAndCategoryAreCleaned() {
        assertEquals(Money(100, "RUB", "other"), MoneyRules.clean(Money(100, "GBP", "casino")))
        assertNull(MoneyRules.clean(Money(0)))
    }

    private val vps = rec("vps", "2026-12-24T10:00", rub(59000, "server"), repeat = Repeat(Freq.MONTH, 1, emptyList(), msk("2026-11-24T10:00")))
    private val items = listOf(
        vps,
        rec("late", "2026-12-19T10:00", rub(50000)),
        rec("today", "2026-12-21T10:00", rub(10000, "sub")),
        rec("far", "2027-03-01T10:00", rub(129000, "domain")),
        rec("task", "2026-12-22T10:00"),
        rec("paid", money = rub(59000, "server", "vps"), status = Status.DONE, completed = "2026-12-02T10:00"),
        rec("taxi", money = rub(45050), status = Status.DONE, completed = "2026-12-20T20:00"),
        rec("old", money = rub(30000), status = Status.DONE, completed = "2026-11-15T10:00"),
        rec("trashed", money = rub(99900), status = Status.DONE, completed = "2026-12-10T10:00", deleted = true),
    )

    @Test
    fun paymentsScreenSections() {
        val o = MoneyRules.overview(items, now)
        assertEquals(listOf("late"), o.overdue.map { it.id })
        assertEquals(listOf("today", "vps"), o.soon.map { it.id })
        assertEquals(listOf("far"), o.later.map { it.id })
        assertEquals(mapOf("RUB" to 69000L), o.soonTotal)
        assertEquals(mapOf("RUB" to 50000L), o.overdueTotal)
        assertEquals(mapOf("RUB" to 59000L), o.monthly)
    }

    @Test
    fun monthTotals() {
        val s = MoneyRules.monthStats(items, now)
        assertEquals(mapOf("RUB" to 59000L + 45050L), s.spent)
        assertEquals(listOf("server" to mapOf("RUB" to 59000L), "other" to mapOf("RUB" to 45050L)), s.byCategory)
        // Сегодняшний и VPS 24-го; следующий раз VPS — 24 января, уже не в этом месяце.
        assertEquals(mapOf("RUB" to 10000L + 59000L), s.left)
        assertEquals(mapOf("RUB" to 30000L), s.previous)
    }

    @Test
    fun expensesAndPaymentsMade() {
        assertEquals(listOf("taxi", "paid", "old"), MoneyRules.expenses(items).map { it.id })
        assertEquals(listOf("paid"), MoneyRules.paidFor(items, "vps").map { it.id })
    }
}
