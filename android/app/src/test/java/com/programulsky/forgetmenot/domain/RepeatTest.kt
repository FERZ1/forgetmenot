package com.programulsky.forgetmenot.domain

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.time.Instant

/**
 * Повторы: общие с сервером и компьютером примеры tools/recurrence/vectors.json.
 * Ответы в них посчитаны перебором по дням — независимо от этой реализации.
 * Файл ищется вверх от каталога, откуда запущены проверки (обычно android/app).
 */
class RepeatVectorsTest {
    private val vectors = JSONObject(vectorsFile().readText(Charsets.UTF_8))

    private fun vectorsFile(): File {
        var dir: File? = File("").absoluteFile
        while (dir != null) {
            val file = File(dir, "tools/recurrence/vectors.json")
            if (file.isFile) return file
            dir = dir.parentFile
        }
        error("не найден tools/recurrence/vectors.json")
    }

    private fun moment(value: Any?): Instant? = if (value == null || value == JSONObject.NULL) null else Instant.parse(value as String)

    private fun rule(o: JSONObject): Repeat {
        val days = o.getJSONArray("days")
        return Repeat(
            freq = Freq.fromWire(o.getString("freq"))!!,
            every = o.getInt("every"),
            days = List(days.length()) { days.getInt(it) },
            anchor = Instant.parse(o.getString("anchor")),
        )
    }

    private fun ints(array: JSONArray): List<Int> = List(array.length()) { array.getInt(it) }

    private fun cases(group: String): List<JSONObject> {
        val array = vectors.getJSONArray(group)
        return List(array.length()) { array.getJSONObject(it) }
    }

    @Test
    fun nextAfterMatchesSharedExamples() {
        for (case in cases("next")) {
            val got = RepeatRules.nextAfter(rule(case.getJSONObject("rule")), Instant.parse(case.getString("after")))
            assertEquals(case.getString("name"), moment(case.get("expected")), got)
        }
    }

    @Test
    fun catchUpMatchesSharedExamples() {
        for (case in cases("catch_up")) {
            val got = RepeatRules.catchUp(
                rule(case.getJSONObject("rule")),
                Instant.parse(case.getString("deadline")),
                ints(case.getJSONArray("reminders")),
                Instant.parse(case.getString("now")),
            )
            assertEquals(case.getString("name"), moment(case.get("expected")), got)
        }
    }

    @Test
    fun afterDoneMatchesSharedExamples() {
        for (case in cases("after_done")) {
            val got = RepeatRules.afterDone(
                rule(case.getJSONObject("rule")),
                Instant.parse(case.getString("deadline")),
                Instant.parse(case.getString("now")),
            )
            assertEquals(case.getString("name"), moment(case.get("expected")), got)
        }
    }
}

class RepeatRulesTest {
    private val monday = Instant.parse("2026-12-21T06:00:00Z")

    @Test
    fun weekWithoutDaysTakesAnchorWeekday() {
        assertEquals(listOf(4), RepeatRules.clean(Repeat(Freq.WEEK, 1, emptyList(), Instant.parse("2026-12-24T15:30:00Z"))).days)
        assertEquals(Repeat(Freq.DAY, 1, emptyList(), monday), RepeatRules.clean(Repeat(Freq.DAY, 0, listOf(1, 9), monday)))
    }

    @Test
    fun historyKeepsOneEntryPerTimeAndDoneWins() {
        val merged = RepeatRules.unionHistory(
            listOf(HistoryEntry(monday, done = false, whenMarked = monday.plusSeconds(100))),
            listOf(HistoryEntry(monday, done = true, whenMarked = monday.plusSeconds(200))),
        )
        assertEquals(listOf(HistoryEntry(monday, true, monday.plusSeconds(200))), merged)
        val many = (0 until 40).map { HistoryEntry(monday.plusSeconds(86_400L * it), true, monday) }
        val cut = RepeatRules.cleanHistory(many)
        assertEquals(RepeatRules.MAX_HISTORY, cut.size)
        assertEquals(monday.plusSeconds(86_400L * 10), cut.first().at)
    }

    @Test
    fun calendarGetsFollowingTimes() {
        val rule = Repeat(Freq.WEEK, 1, listOf(1, 3), monday)
        val got = RepeatRules.occurrences(rule, monday, Instant.parse("2027-01-04T06:00:00Z"))
        assertEquals(
            listOf("2026-12-23T06:00:00Z", "2026-12-28T06:00:00Z", "2026-12-30T06:00:00Z", "2027-01-04T06:00:00Z").map(Instant::parse),
            got,
        )
    }

    @Test
    fun noteDoesNotRepeat() {
        val item = Item(id = "a", title = "Заметка", createdAt = monday, repeat = Repeat(Freq.DAY, 1, emptyList(), monday))
        assertTrue(ContentRules.clean(item).repeat == null)
        val task = item.copy(deadlineAt = monday)
        assertFalse(ContentRules.clean(task).repeat == null)
    }
}
