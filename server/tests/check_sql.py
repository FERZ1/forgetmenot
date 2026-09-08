"""Проверка всех SQL-запросов приложения на настоящем PostgreSQL.

Скрипт разбирает исходники, вытаскивает каждый вызов conn.execute(...) и
скармливает найденный запрос базе через PREPARE. База разбирает запрос, сверяет
имена таблиц и колонок и выводит типы параметров — то есть находит опечатки и
несуществующие поля, ничего при этом не выполняя и не меняя.

Это дешёвая замена интеграционным тестам там, где их запустить негде: код можно
не выполнять, но каждый запрос в нём обязан быть разбираемым.

Запуск:
    python3 tests/check_sql.py                 # только собрать в .sql
    python3 tests/check_sql.py --out /tmp/q.sql
    psql -v ON_ERROR_STOP=1 -d fmn_test -f /tmp/q.sql
"""

from __future__ import annotations

import argparse
import ast
import pathlib
import re
import sys

SOURCE_DIR = pathlib.Path(__file__).resolve().parent.parent / "fmn"

# Куски SQL, которые собираются в коде на лету. Для проверки подставляем
# правдоподобный фрагмент — важно, что остальная часть запроса разбирается.
DYNAMIC_PARTS = {
    "clause": "i.user_id = %s",
    '", ".join(assignments)': "title = %s",
    "assignments": "display_name = %s",
}

# PREPARE не принимает DDL, а такие запросы в коде есть только в накатчике миграций.
DDL_PREFIXES = ("create ", "drop ", "alter ", "comment ")


def sql_from_node(node: ast.AST) -> str | None:
    """Достаёт текст запроса из аргумента execute()."""
    if isinstance(node, ast.Constant) and isinstance(node.value, str):
        return node.value
    if isinstance(node, ast.JoinedStr):
        parts: list[str] = []
        for piece in node.values:
            if isinstance(piece, ast.Constant):
                parts.append(str(piece.value))
            elif isinstance(piece, ast.FormattedValue):
                key = ast.unparse(piece.value)
                if key not in DYNAMIC_PARTS:
                    return None  # незнакомая подстановка — честнее пропустить
                parts.append(DYNAMIC_PARTS[key])
        return "".join(parts)
    return None


def collect() -> list[tuple[str, int, str]]:
    found: list[tuple[str, int, str]] = []
    for path in sorted(SOURCE_DIR.rglob("*.py")):
        tree = ast.parse(path.read_text(encoding="utf-8"), filename=str(path))
        for node in ast.walk(tree):
            if not isinstance(node, ast.Call):
                continue
            func = node.func
            if not (isinstance(func, ast.Attribute) and func.attr == "execute"):
                continue
            if not node.args:
                continue
            sql = sql_from_node(node.args[0])
            if sql is None:
                continue
            sql = sql.strip()
            if not sql or sql.lower().startswith(DDL_PREFIXES):
                continue
            found.append((path.name, node.lineno, sql))
    return found


def to_prepare(sql: str, index: int) -> str:
    """Переводит плейсхолдеры psycopg (%s) в нумерованные ($1, $2, ...)."""
    counter = 0

    def replace(_: re.Match) -> str:
        nonlocal counter
        counter += 1
        return f"${counter}"

    numbered = re.sub(r"%s", replace, sql)
    return f"prepare check_{index} as\n{numbered};"


def main() -> int:
    parser = argparse.ArgumentParser()
    parser.add_argument("--out", default="/tmp/fmn_sql_check.sql")
    args = parser.parse_args()

    statements = collect()
    if not statements:
        print("Не найдено ни одного запроса — это подозрительно.", file=sys.stderr)
        return 1

    lines = ["\\set ON_ERROR_STOP on", ""]
    for index, (filename, lineno, sql) in enumerate(statements, start=1):
        lines.append(f"-- {filename}:{lineno}")
        lines.append(to_prepare(sql, index))
        lines.append("")

    pathlib.Path(args.out).write_text("\n".join(lines), encoding="utf-8")
    print(f"Собрано запросов: {len(statements)} -> {args.out}")
    try:
        for filename, lineno, sql in statements:
            first_line = sql.splitlines()[0][:70]
            print(f"  {filename}:{lineno:<4} {first_line}")
    except BrokenPipeError:
        pass  # вывод обрезали через head — это не ошибка
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
