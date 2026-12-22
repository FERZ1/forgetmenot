// Поиск по задачам и заметкам — на устройстве: сервер видит только шифротекст.
// Ищет каждое слово запроса (все должны найтись) в заголовке, тексте, пунктах
// чек-листа, тегах, названиях категорий и именах файлов; «ё» и «е» — одно.

import { isOpen, type Category, type Item } from "./types";

export function fold(text: string): string {
  return text.toLowerCase().replace(/ё/g, "е");
}

function haystack(item: Item, names: Map<string, string>): string {
  return fold(
    [
      item.title,
      item.body,
      ...item.tags,
      ...item.checklist.map((e) => e.text),
      ...item.categoryIds.map((id) => names.get(id) ?? ""),
      ...item.attachments.map((a) => a.name),
      ...(item.server ? [item.server.group, item.server.hosting, item.server.location, item.server.ip, item.server.specs] : []),
    ].join("\n"),
  );
}

/** Найденное: сначала открытые, среди них — где слова в заголовке, потом свежие. Корзина — в конце. */
export function search(items: Item[], categories: Category[], query: string): Item[] {
  const words = fold(query).split(/\s+/).filter(Boolean);
  if (words.length === 0) return [];
  const names = new Map(categories.map((c) => [c.id, c.name]));
  const rank = (i: Item) => (i.deletedAt !== null ? 2 : isOpen(i) ? 0 : 1);
  const inTitle = (i: Item) => (words.every((w) => fold(i.title).includes(w)) ? 0 : 1);
  return items
    .filter((i) => {
      const hay = haystack(i, names);
      return words.every((w) => hay.includes(w));
    })
    .sort((a, b) => rank(a) - rank(b) || inTitle(a) - inTitle(b) || b.updatedAt - a.updatedAt || a.id.localeCompare(b.id));
}

/** Записи категории: открытые по сроку, затем заметки, затем закрытые. */
export function inCategory(items: Item[], categoryId: string): Item[] {
  return items
    .filter((i) => i.deletedAt === null && i.categoryIds.includes(categoryId))
    .sort((a, b) => {
      const ra = isOpen(a) ? (a.deadlineAt !== null ? 0 : 1) : 2;
      const rb = isOpen(b) ? (b.deadlineAt !== null ? 0 : 1) : 2;
      if (ra !== rb) return ra - rb;
      if (ra === 0) return a.deadlineAt! - b.deadlineAt!;
      return b.updatedAt - a.updatedAt;
    });
}

/** Сколько открытых записей в каждой категории — для боковой колонки. */
export function categoryCounts(items: Item[]): Map<string, number> {
  const counts = new Map<string, number>();
  for (const item of items) {
    if (!isOpen(item)) continue;
    for (const id of item.categoryIds) counts.set(id, (counts.get(id) ?? 0) + 1);
  }
  return counts;
}

/** Все теги — для подсказки при вводе: частые сначала. */
export function knownTags(items: Item[]): string[] {
  const seen = new Map<string, { tag: string; uses: number }>();
  for (const item of items) {
    if (item.deletedAt !== null) continue;
    for (const tag of item.tags) {
      const key = fold(tag);
      const entry = seen.get(key);
      if (entry) entry.uses++;
      else seen.set(key, { tag, uses: 1 });
    }
  }
  return [...seen.values()].sort((a, b) => b.uses - a.uses || a.tag.localeCompare(b.tag)).map((e) => e.tag);
}
