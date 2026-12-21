-- Этап 7: запрос к ИИ из задачи.
--
-- Сам запрос и ответ живут внутри зашифрованного содержимого записи (payload):
-- запрос пишет устройство, ответ — сервер. Здесь — только то, что нужно
-- серверу, чтобы ходить к нейросетям: кому это разрешено, настройки и ключи
-- провайдеров (шифротекстом) и очередь запросов без текстов.

-- ИИ включает владелец сервера для конкретного логина (fmn ai-enable): регистрация
-- открыта, и без этого любой зарегистрировавшийся мог бы гонять запросы через сервер.
alter table users add column ai_enabled boolean not null default false;

-- Провайдер пользователя: название, адрес и модель — одним шифротекстом, ключ —
-- отдельным (его можно убрать, не трогая остального). Оба — ключом данных
-- пользователя, как содержимое записей.
create table ai_providers (
    user_id      uuid        not null references users (id) on delete cascade,
    provider     text        not null check (provider in ('home', 'deepseek', 'glm', 'gemini', 'claude')),
    settings_enc bytea       not null,
    key_enc      bytea,
    updated_at   timestamptz not null default now(),
    primary key (user_id, provider)
);

create table ai_settings (
    user_id          uuid        primary key references users (id) on delete cascade,
    default_provider text        not null default 'home'
                                 check (default_provider in ('home', 'deepseek', 'glm', 'gemini', 'claude')),
    updated_at       timestamptz not null default now()
);

-- Очередь. Ни запроса, ни ответа здесь нет — только какая запись, какой её
-- запрос (id из содержимого записи) и что с ним. Один запрос записи — одна строка.
create table ai_jobs (
    id           bigserial   primary key,
    user_id      uuid        not null references users (id) on delete cascade,
    item_id      uuid        not null references items (id) on delete cascade,
    request_id   uuid        not null,
    provider     text        not null check (provider in ('home', 'deepseek', 'glm', 'gemini', 'claude')),
    status       text        not null default 'queued'
                             check (status in ('queued', 'running', 'waiting', 'done', 'failed', 'cancelled')),
    attempts     integer     not null default 0 check (attempts >= 0),
    next_try_at  timestamptz not null default now(),
    created_at   timestamptz not null default now(),
    started_at   timestamptz,
    finished_at  timestamptz,
    -- Короткий код причины для журнала и сводки (http_401, network, too_long…), без текстов.
    error_code   text        check (error_code is null or length(error_code) <= 40),
    unique (item_id, request_id)
);

create index ai_jobs_due_idx on ai_jobs (provider, next_try_at) where status in ('queued', 'waiting');
create index ai_jobs_user_idx on ai_jobs (user_id, created_at);
create index ai_jobs_finished_idx on ai_jobs (finished_at) where status in ('done', 'failed');

-- Telegram: «ответ ИИ готов» выключается отдельно, как остальные виды сообщений.
alter table telegram_settings add column ai boolean not null default true;
alter table telegram_sent drop constraint telegram_sent_kind_check;
alter table telegram_sent add constraint telegram_sent_kind_check
    check (kind in ('remind', 'overdue', 'summary', 'ai'));
