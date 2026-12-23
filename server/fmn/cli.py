"""Команды обслуживания сервера.

Пользователя можно завести отсюда или зарегистрироваться прямо в приложении
(с 0.5.1, выключается REGISTRATION_OPEN=0). Пароль сбрасывается только здесь:
писем и подтверждений у сервера нет.

Запуск на сервере:

    docker compose exec api python -m fmn.cli create-user ColdPipa
    docker compose exec api python -m fmn.cli list-users
    docker compose exec api python -m fmn.cli passwd ColdPipa
    docker compose exec api python -m fmn.cli disable-user незнакомец
    docker compose exec api python -m fmn.cli enable-user незнакомец
    docker compose exec api python -m fmn.cli key-info
    docker compose exec api python -m fmn.cli housekeeping
    docker compose exec api python -m fmn.cli telegram-token      # токен бота, ввод скрытый
    docker compose exec api python -m fmn.cli telegram-status
    docker compose exec api python -m fmn.cli ai-enable ColdPipa   # ИИ из задач (этап 7)
    docker compose exec api python -m fmn.cli ai-disable незнакомец
    docker compose exec api python -m fmn.cli ai-status
    docker compose exec api python -m fmn.cli release-token        # выкладка сборок из GitHub (0.9.0)
    docker compose exec api python -m fmn.cli release-status

Смена мастер-ключа описана в docs/security.md: она делается отдельным
одноразовым контейнером, которому видны и старый, и новый ключ.
"""

from __future__ import annotations

import argparse
import getpass
import sys
import time
from pathlib import Path
from uuid import UUID

from . import crypto, db, keys
from .config import settings
from .security import WeakPassword, check_policy, hash_password

# Файл моложе этого не трогается: его, возможно, прямо сейчас загружают.
SWEEP_GRACE_SECONDS = 3600

def _ask_password() -> str:
    first = getpass.getpass("Пароль: ")
    second = getpass.getpass("Ещё раз: ")
    if first != second:
        sys.exit("Пароли не совпали, ничего не изменено.")
    return first


def _hash_or_exit(password: str) -> str:
    try:
        check_policy(password)
    except WeakPassword as exc:
        sys.exit(f"Не годится: {exc}.")
    return hash_password(password)


def create_user(args: argparse.Namespace) -> None:
    digest = _hash_or_exit(args.password or _ask_password())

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

        # Ключ данных создаётся сразу, а не при первом входе: так у каждого
        # пользователя он есть с самого начала. Стартовых категорий нет —
        # их заводят в приложении (решение владельца, 18.12.2026).
        keys.data_key(conn, row["id"])

    print(f"Готово. Пользователь {args.login} создан, id {row['id']}.")
    print("Войдите с телефона или ПК: адрес сервера, логин и этот пароль.")


def list_users(_: argparse.Namespace) -> None:
    with db.connection() as conn:
        rows = conn.execute(
            """
            select u.login, u.created_at, u.disabled_at,
                   (select count(*) from devices d
                     where d.user_id = u.id and d.revoked_at is null
                       and d.expires_at > now()) as devices,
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
    digest = _hash_or_exit(args.password or _ask_password())

    with db.connection() as conn:
        row = conn.execute(
            "update users set password_hash = %s where lower(login) = lower(%s) returning id",
            (digest, args.login),
        ).fetchone()
        if row is None:
            sys.exit(f"Пользователь {args.login} не найден.")

        revoked, feed = 0, None
        if not args.keep_devices:
            # Пароль меняют чаще всего потому, что что-то пошло не так. Поэтому
            # по умолчанию все устройства выходят из аккаунта и входят заново.
            revoked = len(conn.execute(
                """
                update devices set revoked_at = now()
                 where user_id = %s and revoked_at is null
             returning id
                """,
                (row["id"],),
            ).fetchall())
            # Ссылка на ленту календаря — такой же ключ к заголовкам задач.
            feed = conn.execute(
                "delete from calendar_feeds where user_id = %s returning user_id", (row["id"],)
            ).fetchone()
            # Telegram мог привязать и тот, кто узнал пароль: привязка — заново.
            conn.execute("delete from telegram_links where user_id = %s", (row["id"],))

    print(f"Пароль для {args.login} изменён.")
    if args.keep_devices:
        print("Вошедшие устройства продолжают работать (--keep-devices).")
    else:
        print(f"Отключено устройств: {revoked}. На каждом нужно войти заново с новым паролем.")
        if feed is not None:
            print("Лента календаря выключена: старая ссылка больше не работает. Включить заново — в настройках приложения.")
        print("Telegram, если был подключён, отвязан: подключить заново — в настройках приложения.")


def disable_user(args: argparse.Namespace) -> None:
    """Отключить пользователя: вход и все его устройства перестают работать,
    лента календаря выключается. Данные остаются — включить можно обратно."""
    with db.connection() as conn:
        row = conn.execute(
            """
            update users set disabled_at = coalesce(disabled_at, now())
             where lower(login) = lower(%s)
         returning id
            """,
            (args.login,),
        ).fetchone()
        if row is None:
            sys.exit(f"Пользователь {args.login} не найден.")
        revoked = len(conn.execute(
            "update devices set revoked_at = now() where user_id = %s and revoked_at is null returning id",
            (row["id"],),
        ).fetchall())
        conn.execute("delete from calendar_feeds where user_id = %s", (row["id"],))
        conn.execute("delete from telegram_links where user_id = %s", (row["id"],))
    print(f"Пользователь {args.login} отключён. Отключено устройств: {revoked}.")
    print("Данные сохранены. Включить обратно: enable-user (устройствам нужно будет войти заново).")


def enable_user(args: argparse.Namespace) -> None:
    with db.connection() as conn:
        row = conn.execute(
            "update users set disabled_at = null where lower(login) = lower(%s) returning id",
            (args.login,),
        ).fetchone()
    if row is None:
        sys.exit(f"Пользователь {args.login} не найден.")
    print(f"Пользователь {args.login} снова может входить.")


def key_info(_: argparse.Namespace) -> None:
    """Каким ключом сейчас работает сервер и подходит ли он к данным в базе."""
    master = keys.master_key()
    with db.connection() as conn:
        rows = conn.execute(
            "select login, dek_wrapped from users order by created_at"
        ).fetchall()

    print(f"Загружен мастер-ключ с отпечатком {master.fingerprint_hex}.")
    if not rows:
        print("Пользователей нет — проверять пока нечего.")
        return
    for row in rows:
        if row["dek_wrapped"] is None:
            state = "ключа данных ещё нет, создастся при первом обращении"
        elif crypto.fingerprint_of(row["dek_wrapped"]) == master.fingerprint_hex:
            state = "подходит"
        else:
            state = f"НЕ подходит: обёрнут ключом {crypto.fingerprint_of(row['dek_wrapped'])}"
        print(f"  {row['login']:<20} {state}")


def rotate_master_key(args: argparse.Namespace) -> None:
    """Переобернуть ключи пользователей новым мастер-ключом.

    Сами записи не перешифровываются — в этом смысл двух уровней ключей.
    Всё происходит в одной транзакции: либо переобёрнуты все, либо никто.
    """
    old = crypto.MasterKey.from_file(args.old_key_file)
    new = crypto.MasterKey.from_file(args.new_key_file)
    if old.fingerprint == new.fingerprint:
        sys.exit("Старый и новый ключ совпадают — менять нечего.")

    rotated = skipped = 0
    with db.connection() as conn:
        rows = conn.execute(
            "select id, login, dek_wrapped from users where dek_wrapped is not null for update"
        ).fetchall()
        for row in rows:
            fingerprint = crypto.fingerprint_of(row["dek_wrapped"])
            if fingerprint == new.fingerprint_hex:
                skipped += 1
                continue
            if fingerprint != old.fingerprint_hex:
                raise SystemExit(
                    f"Ключ пользователя {row['login']} обёрнут третьим ключом ({fingerprint}). "
                    f"Ничего не изменено."
                )
            data_key = old.unwrap(row["dek_wrapped"], row["id"])
            conn.execute(
                "update users set dek_wrapped = %s where id = %s",
                (new.wrap(data_key, row["id"]), row["id"]),
            )
            rotated += 1

        # Токен бота зашифрован ключом, выведенным из мастер-ключа, — его тоже на новый.
        from .telegram import store as telegram_store

        try:
            token = telegram_store.rewrap_token(conn, old, new)
        except crypto.DecryptionError:
            token = False  # уже на новом ключе: прошлая попытка смены дошла до конца

    print(f"Переобёрнуто ключей: {rotated}, уже были на новом ключе: {skipped}.")
    if token:
        print("Токен бота Telegram перешифрован новым ключом.")
    print(f"Новый отпечаток: {new.fingerprint_hex}.")
    print("Теперь замените файл ключа на новый и перезапустите сервер — см. docs/security.md.")


def sweep_attachments(conn, root: Path) -> int:
    """Стереть файлы вложений, у которых больше нет описания в базе.

    Так уходят файлы записей, вычищенных из корзины, и недогруженные куски.
    Расшифровывать для этого ничего не нужно: файл назван по id вложения.
    """
    if not root.is_dir():
        return 0
    cutoff = time.time() - SWEEP_GRACE_SECONDS
    candidates: dict[UUID, Path] = {}
    removed = 0
    for user_dir in root.iterdir():
        if not user_dir.is_dir():
            continue
        for path in user_dir.iterdir():
            try:
                if path.stat().st_mtime > cutoff:
                    continue
            except FileNotFoundError:
                continue
            if path.name.endswith(".part"):
                path.unlink(missing_ok=True)
                removed += 1
                continue
            try:
                candidates[UUID(path.name)] = path
            except ValueError:
                continue
    if candidates:
        kept = {
            row["id"]
            for row in conn.execute(
                "select id from attachments where id = any(%s) and uploaded_at is not null",
                (list(candidates),),
            ).fetchall()
        }
        for attachment_id, path in candidates.items():
            if attachment_id not in kept:
                path.unlink(missing_ok=True)
                removed += 1
    return removed


def housekeeping(_: argparse.Namespace) -> None:
    """Регулярное обслуживание: корзина, статусы, старые попытки входа и устройства,
    файлы удалённых вложений.

    Работает только со служебными полями и ключ шифрования ему не нужен —
    поэтому контейнер обслуживания ключа и не получает.
    """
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
        # Попытки регистрации нужны только для ограничения частоты за последний час.
        conn.execute("delete from registration_attempts where at < now() - interval '1 day'")
        # Telegram: просроченные коды привязки, старые отметки об отправленном.
        from .telegram import store as telegram_store

        telegram_store.housekeeping(conn)
        # ИИ: служебные строки очереди старше месяца (текстов там нет).
        from .ai import store as ai_store

        ai_store.housekeeping(conn)

        stale = conn.execute(
            """
            delete from devices
             where (revoked_at is not null and revoked_at < now() - interval '90 days')
                or expires_at < now() - interval '90 days'
         returning id
            """
        ).fetchall()

    with db.connection() as conn:
        files = sweep_attachments(conn, Path(cfg.attachments_dir))

    print(
        f"Вычищено из корзины: {len(trashed)}. "
        f"Взято в работу: {len(activated)}. "
        f"Забыто попыток входа: {len(attempts)}. "
        f"Удалено старых устройств: {len(stale)}. "
        f"Стёрто файлов удалённых вложений: {files}."
    )


def telegram_token(args: argparse.Namespace) -> None:
    """Задать токен бота Telegram (от @BotFather). Ввод скрытый: в историю команд
    токен не попадает. В базе он хранится зашифрованным."""
    from .telegram import store as telegram_store

    with db.connection() as conn:
        if args.clear:
            telegram_store.clear_token(conn)
            print("Токен удалён: бот замолчит в течение минуты.")
            return
        token = getpass.getpass("Токен бота от @BotFather (ввод не отображается): ").strip()
        if not telegram_store.valid_token(token):
            sys.exit("Это не похоже на токен бота: он выглядит как 123456789:AAH… Ничего не изменено.")
        keys.master_key()
        telegram_store.save_token(conn, token)
    print("Токен сохранён. Сервис telegram подхватит его в течение минуты: "
          "docker compose logs telegram покажет «бот @… запущен».")


def telegram_status(_: argparse.Namespace) -> None:
    with db.connection() as conn:
        bot = conn.execute("select username, updated_at from telegram_bot where id = 1").fetchone()
        linked = conn.execute(
            "select u.login, l.linked_at from telegram_links l join users u on u.id = l.user_id order by l.linked_at"
        ).fetchall()
    if bot is None:
        print("Токен бота не задан: python -m fmn.cli telegram-token")
        return
    name = f"@{bot['username']}" if bot["username"] else "ещё не запущен (проверьте docker compose logs telegram)"
    print(f"Бот: {name}. Токен задан {bot['updated_at']:%d.%m.%Y %H:%M}.")
    print(f"Подключено пользователей: {len(linked)}")
    for row in linked:
        print(f"  {row['login']:<20} с {row['linked_at']:%d.%m.%Y}")


def ai_enable(args: argparse.Namespace) -> None:
    """Включить ИИ пользователю. Регистрация открыта, поэтому по умолчанию ИИ
    выключен у всех: иначе любой зарегистрировавшийся гонял бы запросы через сервер."""
    with db.connection() as conn:
        row = conn.execute(
            "update users set ai_enabled = true where lower(login) = lower(%s) returning login",
            (args.login,),
        ).fetchone()
    if row is None:
        sys.exit(f"Пользователь {args.login} не найден.")
    print(f"ИИ включён для {row['login']}. Дальше — в приложении: Настройки → ИИ (адрес, модель, ключ).")


def ai_disable(args: argparse.Namespace) -> None:
    with db.connection() as conn:
        row = conn.execute(
            "update users set ai_enabled = false where lower(login) = lower(%s) returning id, login",
            (args.login,),
        ).fetchone()
        if row is None:
            sys.exit(f"Пользователь {args.login} не найден.")
        dropped = conn.execute(
            """
            update ai_jobs set status = 'cancelled', finished_at = now(), error_code = 'disabled'
             where user_id = %s and status in ('queued', 'waiting')
            """,
            (row["id"],),
        ).rowcount
    print(f"ИИ выключен для {row['login']}. Снято запросов из очереди: {dropped}. Ключи провайдеров сохранены.")


def ai_status(_: argparse.Namespace) -> None:
    """Кому включён ИИ и что в очереди — без текстов и ключей."""
    with db.connection() as conn:
        users = conn.execute(
            """
            select u.login, array_remove(array_agg(p.provider order by p.provider)
                                         filter (where p.key_enc is not null), null) as keys
              from users u left join ai_providers p on p.user_id = u.id
             where u.ai_enabled
             group by u.login order by u.login
            """
        ).fetchall()
        queue = conn.execute(
            """
            select provider, status, count(*) as n, max(coalesce(finished_at, created_at)) as last
              from ai_jobs where created_at > now() - interval '7 days'
             group by provider, status order by provider, status
            """
        ).fetchall()
        errors = conn.execute(
            """
            select provider, error_code, count(*) as n from ai_jobs
             where status in ('failed', 'waiting') and error_code is not null
               and created_at > now() - interval '7 days'
             group by provider, error_code order by n desc limit 10
            """
        ).fetchall()
    if not users:
        print("ИИ не включён ни одному пользователю: ai-enable <логин>.")
    for row in users:
        keys = ", ".join(row["keys"] or []) or "ключей нет"
        print(f"  {row['login']:<20} ключи: {keys}")
    if queue:
        print("Очередь за неделю:")
        for row in queue:
            print(f"  {row['provider']:<9} {row['status']:<10} {row['n']:>4}   последний {row['last']:%d.%m %H:%M}")
    if errors:
        print("Причины неудач и ожиданий за неделю:")
        for row in errors:
            print(f"  {row['provider']:<9} {row['error_code']:<16} {row['n']:>4}")


def release_token(args: argparse.Namespace) -> None:
    """Токен, с которым GitHub Actions выкладывает сборки на сервер (0.9.0).

    Показывается один раз: в базе остаётся только его хеш. Новый токен сразу
    отменяет прежний — тогда его нужно заменить и в секретах GitHub.
    """
    from . import releases

    with db.connection() as conn:
        if args.revoke:
            done = releases.revoke_token(conn)
            print("Токен выкладки отозван: GitHub больше не сможет выкладывать сборки."
                  if done else "Токена выкладки и так не было.")
            return
        token = releases.new_token(conn)
    print("Токен выкладки (показывается один раз, прежний больше не действует):")
    print()
    print(f"    {token}")
    print()
    print("Вставьте его на github.com: репозиторий → Settings → Secrets and variables → Actions →")
    print("New repository secret, имя FMN_RELEASE_TOKEN. Больше нигде его не храните.")


def release_status(_: argparse.Namespace) -> None:
    """Что лежит в канале обновлений — без токенов."""
    from . import releases

    with db.connection() as conn:
        token = conn.execute("select created_at from release_upload where id = 1").fetchone()
        items = releases.all_of(conn)
    if token is None:
        print("Токен выкладки не задан: python -m fmn.cli release-token")
    else:
        print(f"Токен выкладки задан {token['created_at']:%d.%m.%Y %H:%M}.")
    if not items:
        print("Выпусков пока нет: их выкладывает GitHub Actions после сборки.")
    for release in items:
        exists = "" if release.path().is_file() else " — ФАЙЛА НЕТ НА ДИСКЕ"
        signed = ", подпись есть" if release.signature else ""
        print(f"{release.platform}: {release.version} (сборка {release.build}), "
              f"{release.size / 1024 / 1024:.1f} МБ, {release.uploaded_at:%d.%m.%Y %H:%M}{signed}{exists}")


def reset_sync(_: argparse.Namespace) -> None:
    """Новый отпечаток экземпляра базы.

    Нужен после восстановления базы из резервной копии: устройства увидят
    другой отпечаток и заново выгрузят свои полные копии — всё, что они успели
    изменить после снятия копии, вернётся на сервер.
    """
    import psycopg

    # Отдельное соединение, а не общий пул: команда разовая и должна работать
    # с той базой, что указана в настройках прямо сейчас.
    with psycopg.connect(settings().database_url) as conn:
        row = conn.execute(
            "update server_meta set value = gen_random_uuid()::text where key = 'instance_id' returning value"
        ).fetchone()
    print(f"Новый отпечаток экземпляра: {row[0]}. Устройства выгрузят свои данные заново.")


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

    p = sub.add_parser("passwd", help="Сменить пароль и отключить все устройства")
    p.add_argument("login")
    p.add_argument("--password")
    p.add_argument("--keep-devices", action="store_true",
                   help="Не отключать уже вошедшие устройства")
    p.set_defaults(func=passwd)

    p = sub.add_parser("disable-user", help="Отключить пользователя и все его устройства (данные остаются)")
    p.add_argument("login")
    p.set_defaults(func=disable_user)

    p = sub.add_parser("enable-user", help="Снова разрешить пользователю входить")
    p.add_argument("login")
    p.set_defaults(func=enable_user)

    p = sub.add_parser("key-info", help="Какой мастер-ключ загружен и подходит ли он к базе")
    p.set_defaults(func=key_info)

    p = sub.add_parser("rotate-master-key", help="Переобернуть ключи пользователей новым мастер-ключом")
    p.add_argument("old_key_file")
    p.add_argument("new_key_file")
    p.set_defaults(func=rotate_master_key)

    p = sub.add_parser("housekeeping", help="Корзина, статусы, старые попытки входа")
    p.set_defaults(func=housekeeping)

    p = sub.add_parser("telegram-token", help="Задать токен бота Telegram (ввод скрытый)")
    p.add_argument("--clear", action="store_true", help="Удалить токен и выключить бота")
    p.set_defaults(func=telegram_token)

    p = sub.add_parser("telegram-status", help="Бот Telegram и подключённые пользователи")
    p.set_defaults(func=telegram_status)

    p = sub.add_parser("ai-enable", help="Включить пользователю запросы к ИИ из задач")
    p.add_argument("login")
    p.set_defaults(func=ai_enable)

    p = sub.add_parser("ai-disable", help="Выключить пользователю ИИ (ключи сохраняются)")
    p.add_argument("login")
    p.set_defaults(func=ai_disable)

    p = sub.add_parser("ai-status", help="Кому включён ИИ и что в очереди — без текстов")
    p.set_defaults(func=ai_status)

    p = sub.add_parser("release-token", help="Токен выкладки сборок из GitHub Actions (показывается один раз)")
    p.add_argument("--revoke", action="store_true", help="Отозвать токен: выкладка прекратится")
    p.set_defaults(func=release_token)

    p = sub.add_parser("release-status", help="Какие сборки лежат в канале обновлений")
    p.set_defaults(func=release_status)

    p = sub.add_parser("reset-sync", help="После восстановления базы: устройства выгрузят свои данные заново")
    p.set_defaults(func=reset_sync)

    p = sub.add_parser("migrate", help="Накатить миграции вручную")
    p.set_defaults(func=lambda _: print("Применено:", ", ".join(db.migrate()) or "нечего"))

    args = parser.parse_args(argv)
    args.func(args)


if __name__ == "__main__":
    main()
