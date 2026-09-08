"""Команды обслуживания сервера.

Открытой регистрации в forgetmenot нет: пользователь заводится отсюда. Пока
пользователь один, форма регистрации — лишняя дверь, открытая всему интернету.

Запуск на сервере:

    docker compose exec api python -m fmn.cli create-user ColdPipa
    docker compose exec api python -m fmn.cli list-users
    docker compose exec api python -m fmn.cli passwd ColdPipa
    docker compose exec api python -m fmn.cli housekeeping
"""

from __future__ import annotations

import argparse
import getpass
import sys

from . import db
from .config import settings
from .security import WeakPassword, hash_password


def _ask_password() -> str:
    first = getpass.getpass("Пароль: ")
    second = getpass.getpass("Ещё раз: ")
    if first != second:
        sys.exit("Пароли не совпали, ничего не изменено.")
    return first


def create_user(args: argparse.Namespace) -> None:
    password = args.password or _ask_password()
    try:
        digest = hash_password(password)
    except WeakPassword as exc:
        sys.exit(f"Не годится: {exc}")

    with db.connection() as conn:
        exists = conn.execute(
            "select id from users where lower(login) = lower(%s)", (args.login,)
        ).fetchone()
        if exists:
            sys.exit(f"Пользователь {args.login} уже есть.")

        row = conn.execute(
            """
            insert into users (login, password_hash, display_name, timezone)
                 values (%s, %s, %s, %s)
              returning id
            """,
            (args.login, digest, args.name or args.login, settings().default_timezone),
        ).fetchone()

        # Стартовые категории: пустой экран объяснять некому.
        for position, (name, color) in enumerate(
            [
                ("Основная работа", "#2F5FC4"),
                ("Магазин", "#D9A422"),
                ("ВПН", "#2A8A5F"),
                ("Личное", "#8FB4E8"),
            ]
        ):
            conn.execute(
                "insert into categories (user_id, name, color, position) values (%s, %s, %s, %s)",
                (row["id"], name, color, position),
            )

    print(f"Готово. Пользователь {args.login} создан, id {row['id']}.")
    print("Войдите с телефона или ПК: адрес сервера, логин и этот пароль.")


def list_users(_: argparse.Namespace) -> None:
    with db.connection() as conn:
        rows = conn.execute(
            """
            select u.login, u.display_name, u.created_at, u.disabled_at,
                   (select count(*) from devices d
                     where d.user_id = u.id and d.revoked_at is null) as devices,
                   (select count(*) from items i
                     where i.user_id = u.id and i.deleted_at is null) as items
              from users u order by u.created_at
            """
        ).fetchall()

    if not rows:
        print("Пользователей ещё нет. Заведите первого: create-user <логин>")
        return

    for row in rows:
        state = "отключён" if row["disabled_at"] else "активен"
        print(
            f"{row['login']:<20} {state:<10} "
            f"устройств: {row['devices']:<3} записей: {row['items']:<5} "
            f"с {row['created_at']:%d.%m.%Y}"
        )


def passwd(args: argparse.Namespace) -> None:
    password = args.password or _ask_password()
    try:
        digest = hash_password(password)
    except WeakPassword as exc:
        sys.exit(f"Не годится: {exc}")

    with db.connection() as conn:
        row = conn.execute(
            "update users set password_hash = %s where lower(login) = lower(%s) returning id",
            (digest, args.login),
        ).fetchone()
    if row is None:
        sys.exit(f"Пользователь {args.login} не найден.")
    print(f"Пароль для {args.login} изменён. Ранее вошедшие устройства продолжают работать —")
    print("если нужно выкинуть их, отключите устройства в настройках приложения.")


def housekeeping(_: argparse.Namespace) -> None:
    """Регулярное обслуживание: корзина, статусы, старые попытки входа."""
    cfg = settings()
    with db.connection() as conn:
        trashed = conn.execute(
            "delete from items where deleted_at < now() - make_interval(days => %s) returning id",
            (cfg.trash_days,),
        ).fetchall()

        activated = conn.execute(
            """
            update items i
               set status = 'active'
              from users u
             where u.id = i.user_id
               and i.status = 'planned'
               and i.deleted_at is null
               and i.deadline_at is not null
               and (i.deadline_at at time zone u.timezone)::date
                   <= (now() at time zone u.timezone)::date
         returning i.id
            """
        ).fetchall()

        attempts = conn.execute(
            "delete from login_attempts where at < now() - interval '30 days' returning id"
        ).fetchall()

    print(
        f"Вычищено из корзины: {len(trashed)}. "
        f"Взято в работу: {len(activated)}. "
        f"Забыто попыток входа: {len(attempts)}."
    )


def main(argv: list[str] | None = None) -> None:
    parser = argparse.ArgumentParser(prog="fmn", description="Обслуживание forgetmenot")
    sub = parser.add_subparsers(dest="command", required=True)

    p = sub.add_parser("create-user", help="Завести пользователя")
    p.add_argument("login")
    p.add_argument("--name", help="Отображаемое имя")
    p.add_argument("--password", help="Пароль (иначе спросит скрытым вводом)")
    p.set_defaults(func=create_user)

    p = sub.add_parser("list-users", help="Показать пользователей")
    p.set_defaults(func=list_users)

    p = sub.add_parser("passwd", help="Сменить пароль")
    p.add_argument("login")
    p.add_argument("--password")
    p.set_defaults(func=passwd)

    p = sub.add_parser("housekeeping", help="Корзина, статусы, старые попытки входа")
    p.set_defaults(func=housekeeping)

    p = sub.add_parser("migrate", help="Накатить миграции вручную")
    p.set_defaults(func=lambda _: print("Применено:", ", ".join(db.migrate()) or "нечего"))

    args = parser.parse_args(argv)
    args.func(args)


if __name__ == "__main__":
    main()
