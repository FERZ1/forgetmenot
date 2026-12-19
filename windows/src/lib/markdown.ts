// Разметка текста задачи (markdown) — без HTML: разбор в дерево, а рисует его
// React обычным текстом. Поэтому «<script>» в задаче остаётся просто текстом.
// Поддерживается то, чем пишут заметки: заголовки, списки (и «- [ ]»), цитаты,
// код, жирный, курсив, зачёркнутый, ссылки и голые адреса.

export type Inline =
  | { t: "text"; v: string }
  | { t: "code"; v: string }
  | { t: "b" | "i" | "s"; c: Inline[] }
  | { t: "link"; url: string; c: Inline[] };

export type ListItem = { c: Inline[]; task: boolean | null; depth: number };

export type Block =
  | { t: "p"; lines: Inline[][] }
  | { t: "h"; level: 1 | 2 | 3; c: Inline[] }
  | { t: "list"; ordered: boolean; start: number; items: ListItem[] }
  | { t: "quote"; lines: Inline[][] }
  | { t: "code"; v: string }
  | { t: "hr" };

/** Ссылка, которую можно открыть: только веб и почта. */
export function safeUrl(url: string): string | null {
  const u = url.trim();
  if (/^https?:\/\/[^\s]+$/i.test(u) || /^mailto:[^\s]+$/i.test(u)) return u;
  return null;
}

const INLINE = new RegExp(
  [
    String.raw`\\([\\` + "`" + String.raw`*_~\[\]()#+\-.!>])`, // экранирование
    "`([^`]+)`", // код
    String.raw`\*\*([^*]+?)\*\*|__([^_]+?)__`, // жирный
    "~~([^~]+?)~~", // зачёркнутый
    String.raw`\*([^*\s](?:[^*]*?[^*\s])?)\*|(?<![\p{L}\p{N}_])_([^_\s](?:[^_]*?[^_\s])?)_(?![\p{L}\p{N}_])`, // курсив
    String.raw`\[([^\]]+)\]\(([^)\s]+)\)`, // [текст](адрес)
    String.raw`((?:https?:\/\/|mailto:)[^\s<>()]*[^\s<>().,;:!?'"»)])`, // голый адрес
  ].join("|"),
  "gu",
);

export function parseInline(text: string, depth = 0): Inline[] {
  const out: Inline[] = [];
  const push = (node: Inline) => {
    const last = out[out.length - 1];
    if (node.t === "text" && last?.t === "text") last.v += node.v;
    else out.push(node);
  };
  let at = 0;
  INLINE.lastIndex = 0;
  const re = new RegExp(INLINE.source, INLINE.flags);
  let m: RegExpExecArray | null;
  while ((m = re.exec(text)) !== null) {
    if (m.index > at) push({ t: "text", v: text.slice(at, m.index) });
    at = m.index + m[0].length;
    const [, escaped, code, bold1, bold2, strike, ital1, ital2, linkText, linkUrl, bare] = m;
    const inner = (s: string) => (depth < 4 ? parseInline(s, depth + 1) : [{ t: "text" as const, v: s }]);
    if (escaped !== undefined) push({ t: "text", v: escaped });
    else if (code !== undefined) push({ t: "code", v: code });
    else if (bold1 !== undefined || bold2 !== undefined) push({ t: "b", c: inner(bold1 ?? bold2) });
    else if (strike !== undefined) push({ t: "s", c: inner(strike) });
    else if (ital1 !== undefined || ital2 !== undefined) push({ t: "i", c: inner(ital1 ?? ital2) });
    else if (linkText !== undefined) {
      const url = safeUrl(linkUrl);
      if (url) push({ t: "link", url, c: inner(linkText) });
      else push({ t: "text", v: m[0] });
    } else if (bare !== undefined) push({ t: "link", url: bare, c: [{ t: "text", v: bare }] });
  }
  if (at < text.length) push({ t: "text", v: text.slice(at) });
  return out;
}

const FENCE = /^\s*```/;
const HEADING = /^(#{1,3})\s+(.*?)\s*#*\s*$/;
const RULE = /^\s*([-*_])(\s*\1){2,}\s*$/;
const QUOTE = /^\s*>\s?(.*)$/;
const LIST = /^(\s*)([-*+]|(\d{1,9})[.)])\s+(.*)$/;
const TASK = /^\[([ xXхХ])\]\s+(.*)$/;

export function parseBlocks(text: string): Block[] {
  const lines = text.replace(/\r\n?/g, "\n").split("\n");
  const blocks: Block[] = [];
  let i = 0;
  while (i < lines.length) {
    const line = lines[i];
    if (line.trim() === "") {
      i++;
      continue;
    }
    if (FENCE.test(line)) {
      const body: string[] = [];
      i++;
      while (i < lines.length && !FENCE.test(lines[i])) body.push(lines[i++]);
      i++; // закрывающая
      blocks.push({ t: "code", v: body.join("\n") });
      continue;
    }
    const heading = HEADING.exec(line);
    if (heading) {
      blocks.push({ t: "h", level: heading[1].length as 1 | 2 | 3, c: parseInline(heading[2]) });
      i++;
      continue;
    }
    if (RULE.test(line)) {
      blocks.push({ t: "hr" });
      i++;
      continue;
    }
    if (QUOTE.test(line)) {
      const quoted: Inline[][] = [];
      while (i < lines.length && QUOTE.test(lines[i])) {
        quoted.push(parseInline(QUOTE.exec(lines[i])![1]));
        i++;
      }
      blocks.push({ t: "quote", lines: quoted });
      continue;
    }
    const first = LIST.exec(line);
    if (first) {
      const ordered = first[3] !== undefined;
      const items: ListItem[] = [];
      while (i < lines.length) {
        const m = LIST.exec(lines[i]);
        if (!m || (m[3] !== undefined) !== ordered) break;
        const task = TASK.exec(m[4]);
        items.push({
          c: parseInline(task ? task[2] : m[4]),
          task: task ? task[1] !== " " : null,
          depth: Math.min(3, Math.floor(m[1].replace(/\t/g, "  ").length / 2)),
        });
        i++;
      }
      blocks.push({ t: "list", ordered, start: ordered ? Number(first[3]) : 1, items });
      continue;
    }
    const para: Inline[][] = [];
    while (
      i < lines.length &&
      lines[i].trim() !== "" &&
      !FENCE.test(lines[i]) &&
      !HEADING.test(lines[i]) &&
      !QUOTE.test(lines[i]) &&
      !LIST.test(lines[i]) &&
      !RULE.test(lines[i])
    ) {
      para.push(parseInline(lines[i]));
      i++;
    }
    blocks.push({ t: "p", lines: para });
  }
  return blocks;
}

/** Текст без разметки — для поиска и строки списка. */
export function plainText(text: string): string {
  const flat = (nodes: Inline[]): string =>
    nodes.map((n) => (n.t === "text" || n.t === "code" ? n.v : flat(n.c))).join("");
  return parseBlocks(text)
    .map((b) => {
      switch (b.t) {
        case "p":
        case "quote":
          return b.lines.map(flat).join(" ");
        case "h":
          return flat(b.c);
        case "list":
          return b.items.map((it) => flat(it.c)).join(" ");
        case "code":
          return b.v;
        case "hr":
          return "";
      }
    })
    .join(" ")
    .replace(/\s+/g, " ")
    .trim();
}
