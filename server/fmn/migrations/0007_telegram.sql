-- Этап 6: уведомления в Telegram.
--
-- Токен бота хранится в базе зашифрованным ключом, выведенным из мастер-ключа:
-- в дампе базы его не прочитать, на диске отдельного файла нет. Задаётся
-- командой `python -m fmn.cli telegram-token` (ввод скрытый).

create table telegram_bot (
    id            integer     primary key default 1 check (id = 1),
    token_enc     bytea       not null,
    -- Имя бота (@username) сервис узнаёт у Telegram при старте: из него
    -- приложения собирают ссылку для привязки.
    username      text,
    -- С какого обновления продолжать приём: после перезапуска старые нажатия
    -- не обрабатываются повторно.
    update_offset bigint      not null default 0,
    updated_at    timestamptz not null default now()
);

-- Чат пользователя. Один чат — один пользователь, у пользователя — один чат.
create table telegram_links (
    user_id    uuid        primary key references users (id) on delete cascade,
    chat_id    bigint      not null unique,
    linked_at  timestamptz not null default now()
);

-- Одноразовые коды привязки: живут 15 минут, в базе — только хеш.
create table telegram_link_codes (
    code_hash  bytea       primary key,
    user_id    uuid        not null references users (id) on delete cascade,
    expires_at timestamptz not null
);
create index telegram_link_codes_user_idx on telegram_link_codes (user_id);

-- Что присылать. Строка появляется при привязке; без неё — всё по умолчанию.
create table telegram_settings (
    user_id    uuid        primary key references users (id) on delete cascade,
    payments   boolean     not null default true,
    tasks      boolean     not null default true,
    summary    boolean     not null default true,
    summary_at time        not null default '09:00',
    updated_at timestamptz not null default now()
);

-- Отправленные сообщения: одно напоминание — одно сообщение, даже после
-- перезапуска сервиса. kind: remind — напоминание по сроку, overdue —
-- ежедневное о просроченном платеже, summary — утренняя сводка (без записи).
-- fire_at у напоминания — момент срабатывания, у просрочки и сводки — день.
create table telegram_sent (
    id          bigserial   primary key,
    user_id     uuid        not null references users (id) on delete cascade,
    item_id     uuid,
    kind        text        not null check (kind in ('remind', 'overdue', 'summary')),
    fire_at     timestamptz not null,
    -- Срок, о котором было сообщение, и смещение напоминания: по ним кнопка
    -- «Готово» понимает, что запись с тех пор не сдвинули.
    deadline_at timestamptz,
    offset_min  integer,
    chat_id     bigint      not null,
    message_id  bigint,
    sent_at     timestamptz not null default now(),
    unique nulls not distinct (user_id, item_id, kind, fire_at)
);
create index telegram_sent_sent_idx on telegram_sent (sent_at);

-- Нажатия «Готово» и «Оплачено»: прежнее состояние записи — чтобы «Отменить»
-- вернуло всё как было. Зашифровано ключом пользователя; хранится двое суток.
create table telegram_actions (
    id          uuid        primary key,
    user_id     uuid        not null references users (id) on delete cascade,
    item_id     uuid        not null,
    sent_id     bigint      references telegram_sent (id) on delete set null,
    before_enc  bytea       not null,
    rev_after   bigint      not null,
    expense_id  uuid,
    created_at  timestamptz not null default now(),
    undone_at   timestamptz
);
create index telegram_actions_created_idx on telegram_actions (created_at);
