package com.programulsky.forgetmenot.domain

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Duration
import java.time.Instant

/** Раздел «Серверы» (этап 8). Те же случаи — у компьютера (windows/src/lib/servers.test.ts). */
class ServersTest {
    private val now = Instant.parse("2026-12-22T09:00:00Z")
    private val monthly = Repeat(Freq.MONTH, 1, emptyList(), now + Duration.ofDays(3))
    private val quarterly = Repeat(Freq.MONTH, 3, emptyList(), now + Duration.ofDays(10))

    private fun server(
        id: String,
        info: ServerInfo,
        amount: Long? = null,
        repeat: Repeat = monthly,
        status: Status = Status.PLANNED,
        deleted: Boolean = false,
    ) = Item(
        id = id,
        title = id,
        status = status,
        createdAt = now - Duration.ofDays(40),
        deletedAt = if (deleted) now else null,
        money = amount?.let { Money(it, "RUB", "server") },
        repeat = if (amount != null) repeat else null,
        deadlineAt = if (amount != null) repeat.anchor else null,
        server = info,
    )

    private val fleet = listOf(
        server("NL-2", ServerInfo(group = "ВПН", hosting = "Hostoff", location = "Нидерланды", ip = "203.0.113.11"), 90000),
        server("NL-1", ServerInfo(group = "впн", hosting = "hostoff", location = "Нидерланды", ip = "203.0.113.10"), 270000, quarterly),
        server("PL-1", ServerInfo(group = "ВПН", hosting = "Hostoff", location = "Польша"), 90000),
        server("RU-1", ServerInfo(group = "ВПН", hosting = "ServHosting", location = "Россия"), 65000),
        server("Бот", ServerInfo(group = "Боты", hosting = "Timeweb", location = "Россия"), 48800),
        server("Без группы", ServerInfo(hosting = "Timeweb")),
        server("Старый", ServerInfo(group = "ВПН", hosting = "Hostoff"), 90000, status = Status.CANCELLED),
        server("Удалённый", ServerInfo(group = "ВПН"), deleted = true),
        server("Не сервер", ServerInfo(), 10000).copy(server = null),
    )

    @Test
    fun purposeThenHostingIgnoringCaseEmptyLast() {
        val view = ServerRules.view(fleet, ServerGrouping.GROUP)
        assertEquals(listOf("Боты", "ВПН", ""), view.groups.map { it.title })
        val vpn = view.groups[1]
        assertEquals(listOf("Hostoff", "ServHosting"), vpn.subgroups.map { it.title })
        assertEquals(listOf("NL-1", "NL-2", "PL-1"), vpn.subgroups[0].servers.map { it.id })
        assertEquals(6, view.count)
    }

    @Test
    fun monthlyQuarterIsDividedSwitchedOffAndUnpaidAreNotCounted() {
        val view = ServerRules.view(fleet, ServerGrouping.GROUP)
        val vpn = view.groups[1]
        assertEquals(mapOf("RUB" to 90000L + 90000 + 90000 + 65000), vpn.monthly)
        assertEquals(mapOf("RUB" to 270000L), vpn.subgroups[0].monthly)
        assertEquals(mapOf("RUB" to 335000L + 48800), view.monthly)
        assertEquals(emptyMap<String, Long>(), ServerRules.monthly(fleet[6]))
        assertEquals(emptyMap<String, Long>(), ServerRules.monthly(fleet[5]))
        assertTrue(ServerRules.hasTotals(view.monthly))
        assertFalse(ServerRules.hasTotals(emptyMap()))
        assertFalse(ServerRules.hasTotals(mapOf("RUB" to 0L)))
    }

    @Test
    fun switchedOffSeparatelyDeletedAndPlainNowhere() {
        val view = ServerRules.view(fleet, ServerGrouping.GROUP)
        assertEquals(listOf("Старый"), view.inactive.map { it.id })
        val all = view.groups.flatMap { g -> g.servers.map { it.id } }
        assertFalse("Удалённый" in all)
        assertFalse("Не сервер" in all)
    }

    @Test
    fun byHostingAndByCountry() {
        val byHosting = ServerRules.view(fleet, ServerGrouping.HOSTING)
        assertEquals(listOf("Hostoff", "ServHosting", "Timeweb"), byHosting.groups.map { it.title })
        assertEquals(listOf("Нидерланды", "Польша"), byHosting.groups[0].subgroups.map { it.title })
        val byCountry = ServerRules.view(fleet, ServerGrouping.LOCATION)
        assertEquals(listOf("Нидерланды", "Польша", "Россия", ""), byCountry.groups.map { it.title })
        assertEquals(listOf("ServHosting", "Timeweb"), byCountry.groups[2].subgroups.map { it.title })
    }

    @Test
    fun numbersInNamesAreNumbers() {
        val names = listOf("NL-10", "NL-2", "nl-1")
        assertEquals(listOf("nl-1", "NL-2", "NL-10"), names.sortedWith(ServerRules.naturalOrder()))
    }

    @Test
    fun sectionIsVisibleWhenEnabledOrServersExist() {
        assertFalse(ServerRules.visible(false, emptyList()))
        assertTrue(ServerRules.visible(true, emptyList()))
        assertTrue(ServerRules.visible(false, fleet))
        assertFalse(ServerRules.visible(false, listOf(fleet[7])))
    }

    @Test
    fun billingPeriod() {
        assertEquals(Period.MONTH, ServerRules.periodOf(monthly))
        assertEquals(Period.QUARTER, ServerRules.periodOf(quarterly))
        assertEquals(Period.HALF, ServerRules.periodOf(monthly.copy(every = 6)))
        assertEquals(Period.YEAR, ServerRules.periodOf(monthly.copy(freq = Freq.YEAR)))
        assertNull(ServerRules.periodOf(monthly.copy(every = 2)))
        assertTrue(ServerRules.isCustom(monthly.copy(every = 2)))
        assertFalse(ServerRules.isCustom(null))
        assertNull(ServerRules.periodOf(null))
    }

    @Test
    fun hintsFrequentFirstWithoutRepeats() {
        assertEquals(listOf("Hostoff", "Timeweb", "ServHosting"), ServerRules.knownValues(fleet, ServerField.HOSTING))
        assertEquals(listOf("ВПН", "Боты"), ServerRules.knownValues(fleet, ServerField.GROUP))
    }

    @Test
    fun panelLinkOnlyHttpLikeTheServer() {
        assertTrue(ServerRules.validLink("https://my.hostoff.example/servers/42"))
        assertTrue(ServerRules.validLink(" HTTP://panel.example "))
        for (bad in listOf("javascript:alert(1)", "ftp://hoster.example", "https://a b.example", "https://панель.рф", "http://x")) {
            assertFalse(bad, ServerRules.validLink(bad))
        }
        val clean = ServerRules.clean(ServerInfo(group = " ВПН\t", ip = " 203.0.113.10\n2001:db8::1 ", panel = "javascript:alert(1)"))
        assertEquals(ServerInfo(group = "ВПН", ip = "203.0.113.10 2001:db8::1"), clean)
        assertEquals(60, ServerRules.clean(ServerInfo(group = "а".repeat(80))).group.length)
    }

    @Test
    fun firstAddressIsCopied() {
        assertEquals("203.0.113.10", ServerRules.firstIp(" 203.0.113.10, 2001:db8::1"))
        assertEquals("", ServerRules.firstIp(""))
    }
}

/** Характеристики полями (0.10.1). Те же случаи — у компьютера (windows/src/lib/servers.test.ts). */
class SpecsTest {
    private fun specs(cpu: String = "", ram: String = "", ssd: String = "", gpu: String = "", rest: String = "") =
        ServerSpecs(cpu, ram, ssd, gpu, rest)

    @Test
    fun plainNumbersGoInOrder() {
        assertEquals(specs("1", "1", "30"), Specs.split("1/1/30"))
        assertEquals(specs("8", "32", "500", "RTX 4090"), Specs.split("8 / 32 / 500 / RTX 4090"))
        assertEquals(specs(), Specs.split(""))
    }

    @Test
    fun labelsSendPartsToTheirFieldsInAnyOrder() {
        assertEquals(specs("2", "4", "60"), Specs.split("2 CPU / 4 RAM / 60 SSD"))
        assertEquals(specs("2 vCPU", "4 GB DDR4", "60"), Specs.split("60 SSD / 2 vCPU / 4 GB DDR4"))
        assertEquals(specs("4", "", "", "A100"), Specs.split("CPU 4 / GPU A100"))
        assertEquals(specs("2 ядра", "2 ГБ ОЗУ", "40 ГБ NVMe"), Specs.split("2 ядра / 2 ГБ ОЗУ / 40 ГБ NVMe"))
    }

    @Test
    fun unclearPartsAreKeptInOther() {
        assertEquals(specs(rest = "Ryzen 9 7950X, 128 GB ECC, 2x NVMe 2TB"), Specs.split("Ryzen 9 7950X, 128 GB ECC, 2x NVMe 2TB"))
        assertEquals(specs("1", "2", "3", "4", "5"), Specs.split("1/2/3/4/5"))
        assertEquals(specs("2", rest = "4 CPU"), Specs.split("2 CPU / 4 CPU"))
    }

    @Test
    fun labelIsAddedOnlyWhenMissing() {
        assertEquals("1 CPU / 1 RAM / 30 SSD", Specs.join(specs("1", "1", "30")))
        assertEquals("2 vCPU / 4 GB DDR4 / 60 NVMe / RTX 4090", Specs.join(specs("2 vCPU", "4 GB DDR4", "60 NVMe", "RTX 4090")))
        assertEquals("4 CPU / A100 GPU", Specs.join(specs("4", gpu = "A100")))
        assertEquals("2 4 CPU / ещё что-то", Specs.join(specs(" 2 / 4 ", rest = "ещё что-то")))
        assertEquals("", Specs.join(specs()))
    }

    @Test
    fun roundTripKeepsTheFields() {
        for (s in listOf(specs("1", "1", "30"), specs("2 vCPU", "4 GB DDR4", "60 NVMe", "RTX 4090"), specs("4", gpu = "A100"), specs(ram = "8"))) {
            assertEquals(s, Specs.split(Specs.join(s)))
        }
        val longest = specs(
            "1".repeat(SpecSlot.CPU.max), "2".repeat(SpecSlot.RAM.max), "3".repeat(SpecSlot.SSD.max),
            "4".repeat(SpecSlot.GPU.max), "5".repeat(Specs.MAX_REST),
        )
        assertTrue(Specs.join(longest).length <= ServerRules.MAX_LINE)
    }
}
