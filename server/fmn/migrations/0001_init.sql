-- forgetmenot · миграция 0001 · базовая схема
-- PostgreSQL 16. Всё время хранится в UTC, показывается по Europe/Moscow.

-- ---------------------------------------------------------------- пользователи

create table users (
    id                uuid primary key default gen_random_uuid(),
    login             text        not null,
    password_hash     text        not null,
    display_name      text        not null default '',
    lang              text        not null default 'ru'  check (lang in ('ru', 'en')),
    timezone          text        not null default 'Europe/Moscow',
    quiet_from        time        not null default '23:00',
    quiet_to          time        not null default '08:00',
    quiet_enabled     boolean     not null default true,
    settings          jsonb       not null default '{}'::jsonb,
    created_at        timestamptz not null default now(),
    disabled_at       timestamptz
);

-- Логин нечувствителен к регистру: «Ivan» и «ivan» — один человек.
create unique index users_login_key on users (lower(login));

-- ------------------------------------------------------------------ устройства
-- Токен доступа хранится только хешем: утечка базы не даёт войти.

create table devices (
    id                uuid primary key default gen_random_uuid(),
    user_id           uuid        not null references users (id) on delete cascade,
    name              text        not null default '',
    platform          text        not null default 'other'
                          check (platform in ('android', 'windows', 'other')),
    token_hash        text        not null,
    settings          jsonb       not null default '{}'::jsonb,
    created_at        timestamptz not null default now(),
    last_seen_at      timestamptz,
    revoked_at        timestamptz
);

create unique index devices_token_key on devices (token_hash);
create index devices_user_idx on devices (user_id) where revoked_at is null;

-- ------------------------------------------------------------- попытки входа
-- Нужны для ограничения перебора пароля. Чистятся воркером.

create table login_attempts (
    id                bigserial primary key,
    login             text        not null,
    ip                inet,
    ok                boolean     not null,
    at                timestamptz not null default now()
);

create index login_attempts_lookup_idx on login_attempts (lower(login), at desc);

-- -------------------------------------------------------------------- категории
-- Верхний уровень структуры: немного, с цветом, главный фильтр.

create table categories (
    id                uuid primary key default gen_random_uuid(),
    user_id           uuid        not null references users (id) on delete cascade,
    name              text        not null,
    color             text        not null default '#2F5FC4',
    position          integer     not null default 0,
    created_at        timestamptz not null default now()
);

create unique index categories_name_key on categories (user_id, lower(name));

-- ----------------------------------------------------------------------- записи
-- Заметка и задача — одна сущность. deadline_at пустой = заметка.
-- id приходит с клиента: запись существует до всякой связи с сервером.

create table items (
    id                uuid primary key,
    user_id           uuid        not null references users (id) on delete cascade,
    title             text        not null,
    body              text        not null default '',
    deadline_at       timestamptz,
    status            text        not null default 'planned'
                          check (status in ('planned', 'active', 'done', 'cancelled')),
    priority          text        not null default 'normal'
                          check (priority in ('low', 'normal', 'high', 'critical')),
    parent_id         uuid        references items (id) on delete cascade,
    reminders         integer[]   not null default '{60,15,0}',
    recurrence        text,
    created_at        timestamptz not null default now(),
    updated_at        timestamptz not null default now(),
    completed_at      timestamptz,
    cancelled_at      timestamptz,
    deleted_at        timestamptz,
    rev               bigint      not null default 1,
    updated_by_device uuid        references devices (id) on delete set null,
    search            tsvector generated always as (
                          to_tsvector('russian', title || ' ' || body)
                      ) stored,

    -- Подзадача не имеет собственного срока: он только у родителя.
    constraint items_subtask_has_no_deadline
        check (parent_id is null or deadline_at is null),
    -- Заметка без срока не может ждать напоминаний.
    constraint items_reminders_need_deadline
        check (deadline_at is not null or reminders = '{}'::integer[])
);

create index items_deadline_idx  on items (user_id, deadline_at)
    where deleted_at is null and status in ('planned', 'active');
create index items_status_idx    on items (user_id, status) where deleted_at is null;
create index items_parent_idx    on items (parent_id)       where parent_id is not null;
create index items_trash_idx     on items (deleted_at)      where deleted_at is not null;
create index items_search_idx    on items using gin (search);

-- --------------------------------------------------------- категории и теги записи

create table item_categories (
    item_id           uuid not null references items (id) on delete cascade,
    category_id       uuid not null references categories (id) on delete cascade,
    primary key (item_id, category_id)
);

create index item_categories_category_idx on item_categories (category_id);

create table item_tags (
    item_id           uuid not null references items (id) on delete cascade,
    tag               text not null,
    primary key (item_id, tag)
);

create index item_tags_tag_idx on item_tags (tag);

-- ----------------------------------------------------------------- чек-листы

create table checklist_items (
    id                uuid primary key default gen_random_uuid(),
    item_id           uuid        not null references items (id) on delete cascade,
    text              text        not null,
    done              boolean     not null default false,
    position          integer     not null default 0,
    created_at        timestamptz not null default now()
);

create index checklist_item_idx on checklist_items (item_id, position);

-- ----------------------------------------------------------------- вложения

create table attachments (
    id                uuid primary key default gen_random_uuid(),
    item_id           uuid        not null references items (id) on delete cascade,
    filename          text        not null,
    mime              text        not null default 'application/octet-stream',
    size_bytes        bigint      not null,
    storage_key       text        not null,
    created_at        timestamptz not null default now(),

    constraint attachments_size_limit check (size_bytes > 0 and size_bytes <= 26214400)
);

create index attachments_item_idx on attachments (item_id);

-- ------------------------------------------------ реакции на напоминания
-- По ним гаснут остальные устройства пользователя.

create table reminder_acks (
    id                bigserial primary key,
    item_id           uuid        not null references items (id) on delete cascade,
    device_id         uuid        references devices (id) on delete set null,
    offset_min        integer     not null,
    action            text        not null
                          check (action in ('shown', 'done', 'snooze', 'open', 'dismiss')),
    snooze_until      timestamptz,
    acted_at          timestamptz not null default now()
);

create index reminder_acks_item_idx on reminder_acks (item_id, acted_at desc);

-- ------------------------------------------------------------ журнал изменений
-- Основа синхронизации на этапе 2. Заполняется триггером.

create table change_log (
    id                bigserial primary key,
    user_id           uuid        not null references users (id) on delete cascade,
    entity            text        not null,
    entity_id         uuid        not null,
    op                text        not null check (op in ('insert', 'update', 'delete')),
    rev               bigint      not null,
    device_id         uuid,
    at                timestamptz not null default now()
);

create index change_log_feed_idx on change_log (user_id, id);

-- --------------------------------------------------------- лента календаря

create table calendar_feeds (
    user_id           uuid primary key references users (id) on delete cascade,
    token             text        not null,
    enabled           boolean     not null default false,
    created_at        timestamptz not null default now(),
    last_fetched_at   timestamptz,
    fetch_count       bigint      not null default 0
);

create unique index calendar_feeds_token_key on calendar_feeds (token);

-- --------------------------------------------------------------------- триггеры
-- Ревизия и отметка времени растут сами. Никакой код не может забыть их обновить.

-- clock_timestamp(), а не now(): now() возвращает время начала транзакции и
-- не меняется внутри неё, поэтому две правки одной записи в одной транзакции
-- получили бы одинаковое время изменения.
create function bump_revision() returns trigger as $$
begin
    new.updated_at := clock_timestamp();
    new.rev := old.rev + 1;
    return new;
end;
$$ language plpgsql;

-- Условия WHEN здесь быть не может: в таблице есть генерируемая колонка search,
-- а ссылаться на неё в BEFORE-триггере PostgreSQL не разрешает. Поэтому ревизия
-- растёт на каждом UPDATE. Холостое обновление вызовет лишнюю синхронизацию —
-- это дешевле, чем незамеченное изменение.
create trigger items_bump_revision
    before update on items
    for each row
    execute function bump_revision();

create function log_item_change() returns trigger as $$
begin
    if tg_op = 'INSERT' then
        insert into change_log (user_id, entity, entity_id, op, rev, device_id)
             values (new.user_id, 'item', new.id, 'insert', new.rev, new.updated_by_device);
        return new;
    elsif tg_op = 'UPDATE' then
        insert into change_log (user_id, entity, entity_id, op, rev, device_id)
             values (new.user_id, 'item', new.id, 'update', new.rev, new.updated_by_device);
        return new;
    else
        insert into change_log (user_id, entity, entity_id, op, rev, device_id)
             values (old.user_id, 'item', old.id, 'delete', old.rev, old.updated_by_device);
        return old;
    end if;
end;
$$ language plpgsql;

create trigger items_log_change
    after insert or update or delete on items
    for each row
    execute function log_item_change();
