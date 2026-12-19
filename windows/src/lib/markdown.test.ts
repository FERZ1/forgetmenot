import { describe, expect, it } from "vitest";
import { parseBlocks, parseInline, plainText, safeUrl } from "./markdown";

describe("разметка", () => {
  it("жирный, курсив, код и зачёркнутый", () => {
    expect(parseInline("проверить **совместимость памяти** и *БП*, `nvme0` ~~старое~~")).toEqual([
      { t: "text", v: "проверить " },
      { t: "b", c: [{ t: "text", v: "совместимость памяти" }] },
      { t: "text", v: " и " },
      { t: "i", c: [{ t: "text", v: "БП" }] },
      { t: "text", v: ", " },
      { t: "code", v: "nvme0" },
      { t: "text", v: " " },
      { t: "s", c: [{ t: "text", v: "старое" }] },
    ]);
  });

  it("подчёркивания внутри слов — не курсив", () => {
    expect(parseInline("файл my_config_file.json")).toEqual([{ t: "text", v: "файл my_config_file.json" }]);
    expect(parseInline("_важно_")).toEqual([{ t: "i", c: [{ t: "text", v: "важно" }] }]);
  });

  it("ссылки: только веб и почта", () => {
    expect(parseInline("[схема](https://example.com/a?b=1)")).toEqual([
      { t: "link", url: "https://example.com/a?b=1", c: [{ t: "text", v: "схема" }] },
    ]);
    expect(parseInline("[x](javascript:alert(1))")[0]).toMatchObject({ t: "text" });
    expect(parseInline("см. https://forgetmenot.programulsky.com/health.")).toEqual([
      { t: "text", v: "см. " },
      { t: "link", url: "https://forgetmenot.programulsky.com/health", c: [{ t: "text", v: "https://forgetmenot.programulsky.com/health" }] },
      { t: "text", v: "." },
    ]);
    expect(safeUrl("file:///C:/Windows")).toBeNull();
  });

  it("экранирование и HTML — просто текст", () => {
    expect(parseInline("\\*не курсив\\*")).toEqual([{ t: "text", v: "*не курсив*" }]);
    expect(parseInline("<script>alert(1)</script>")).toEqual([{ t: "text", v: "<script>alert(1)</script>" }]);
  });

  it("блоки: заголовок, список с задачами, цитата, код, абзац", () => {
    const blocks = parseBlocks("# План\n- [x] память\n- [ ] БП\n\n> клиент заберёт после 15:00\n\n```\nsmartctl -a\n```\nстрока 1\nстрока 2");
    expect(blocks.map((b) => b.t)).toEqual(["h", "list", "quote", "code", "p"]);
    const list = blocks[1] as Extract<(typeof blocks)[number], { t: "list" }>;
    expect(list.items.map((i) => i.task)).toEqual([true, false]);
    expect((blocks[3] as { v: string }).v).toBe("smartctl -a");
    expect((blocks[4] as { lines: unknown[] }).lines).toHaveLength(2);
  });

  it("нумерованный список и текст без разметки", () => {
    const [list] = parseBlocks("3. третий\n4. четвёртый");
    expect(list).toMatchObject({ t: "list", ordered: true, start: 3 });
    expect(plainText("**Собрать** ПК — [схема](https://x.ru)\n- пункт")).toBe("Собрать ПК — схема пункт");
  });
});
