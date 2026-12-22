package com.programulsky.forgetmenot.domain

import java.util.Locale

/**
 * Поиск по задачам и заметкам — на телефоне: сервер видит только шифротекст.
 * Ищет каждое слово запроса (все должны найтись) в заголовке, тексте, пунктах
 * чек-листа, тегах, названиях категорий, именах файлов и сведениях о сервере;
 * «ё» и «е» — одно.
 * Тот же поиск, что у компьютера (windows/src/lib/search.ts).
 */
object Search {
    fun fold(text: String): String = text.lowercase(Locale.ROOT).replace('ё', 'е')

    private fun haystack(item: Item, names: Map<String, String>): String = fold(
        buildList<String> {
            add(item.title)
            add(item.body)
            addAll(item.tags)
            addAll(item.checklist.map { it.text })
            addAll(item.categoryIds.map { names[it].orEmpty() })
            addAll(item.attachments.map { it.name })
            item.server?.let { addAll(listOf(it.group, it.hosting, it.location, it.ip, it.specs)) }
        }.joinToString("\n"),
    )

    /** Найденное: сначала открытые, среди них — где слова в заголовке, потом свежие. Корзина — в конце. */
    fun search(items: List<Item>, categories: List<Category>, query: String): List<Item> {
        val words = fold(query).split(Regex("\\s+")).filter { it.isNotEmpty() }
        if (words.isEmpty()) return emptyList()
        val names = categories.associate { it.id to it.name }
        fun rank(i: Item) = when {
            i.inTrash -> 2
            i.isOpen -> 0
            else -> 1
        }
        fun inTitle(i: Item) = if (words.all { fold(i.title).contains(it) }) 0 else 1
        return items
            .filter { item ->
                val hay = haystack(item, names)
                words.all { hay.contains(it) }
            }
            .sortedWith(
                compareBy<Item> { rank(it) }
                    .thenBy { inTitle(it) }
                    .thenByDescending { it.updatedAt }
                    .thenBy { it.id },
            )
    }

    /** Сколько открытых записей в каждой категории. */
    fun categoryCounts(items: List<Item>): Map<String, Int> {
        val counts = HashMap<String, Int>()
        for (item in items) {
            if (!item.isOpen) continue
            for (id in item.categoryIds) counts[id] = (counts[id] ?: 0) + 1
        }
        return counts
    }

    /** Все теги — для подсказки при вводе: частые сначала. */
    fun knownTags(items: List<Item>): List<String> {
        val seen = LinkedHashMap<String, Pair<String, Int>>()
        for (item in items) {
            if (item.inTrash) continue
            for (tag in item.tags) {
                val key = fold(tag)
                val entry = seen[key]
                seen[key] = if (entry == null) tag to 1 else entry.first to entry.second + 1
            }
        }
        return seen.values.sortedWith(compareByDescending<Pair<String, Int>> { it.second }.thenBy { it.first }).map { it.first }
    }
}
