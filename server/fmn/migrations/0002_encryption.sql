-- forgetmenot · миграция 0002 · шифрование содержимого и исправления аудита
--
-- Что меняется:
--   * заголовки, тексты и правила повторения записей уходят в зашифрованное
--     поле payload; открытые колонки title, body, recurrence удаляются;
--   * названия категорий, теги, пункты чек-листов и имена вложений хранятся
--     зашифрованными; для сравнения — слепые индексы (*_bidx);
--   * полнотекстовый индекс по содержимому удаляется: база больше не видит
--     текста, и искать в нём на сервере нечем. Поиск живёт на устройствах;
--   * у пользователя появляется обёрнутый ключ данных (dek_wrapped);
--   * у токенов устройств появляется срок жизни;
--   * в журнале попыток входа вместо логина — его ключевой хеш;
--   * токен календарной ленты хранится хешем, как и токены устройств.
--
-- Миграция рассчитана на базу без пользовательских данных. Зашифровать уже
-- лежащие открытые данные одним SQL нельзя: ключ живёт вне базы. Поэтому
-- при наличии таких данных миграция останавливается и ничего не меняет.

do $$
begin
    if exists (select 1 from items)
       or exists (select 1 from categories)
       or exists (select 1 from item_tags)
       or exists (select 1 from checklist_items)
       or exists (select 1 from attachments)
    then
        raise exception using
            message = 'В базе есть записи, сохранённые до включения шифрования.',
            hint = 'Если это проверочные данные — пересоздайте базу: '
                   'docker compose down -v, затем docker compose up -d. '
                   'Если данные настоящие — ничего не удаляйте: для них нужна отдельная перешифровка.';
    end if;
end $$;

-- ---------------------------------------------------------------- пользователи
-- Ключ данных пользователя, обёрнутый мастер-ключом. Создаётся приложением
-- при первом обращении: у самой базы мастер-ключа нет и быть не должно.

alter table users add column dek_wrapped bytea;

-- ------------------------------------------------------------------ устройства

alter table devices add column expires_at timestamptz;
update devices set expires_at = now() + interval '90 days' where expires_at is null;
alter table devices alter column expires_at set not null;

-- ------------------------------------------------------------- попытки входа
-- Логин заменяется ключевым хешем: в поле логина иногда вводят пароль.

delete from login_attempts;
alter table login_attempts drop column login;
alter table login_attempts add column login_hmac text not null;

create index login_attempts_pair_idx on login_attempts (login_hmac, ip, at desc);
create index login_attempts_ip_idx   on login_attempts (ip, at desc);

-- -------------------------------------------------------------------- категории

alter table categories drop column name;
alter table categories add column name_enc  bytea not null;
alter table categories add column name_bidx text  not null;

create unique index categories_name_key on categories (user_id, name_bidx);

-- ----------------------------------------------------------------------- записи
-- Генерируемая колонка поиска зависит от title и body — она уходит первой.

drop index if exists items_search_idx;
alter table items drop column search;
alter table items drop column title;
alter table items drop column body;
alter table items drop column recurrence;
alter table items add column payload bytea not null;

comment on column items.payload is
    'AES-256-GCM: заголовок, текст и правило повторения. Ключ — у пользователя, обёрнут мастер-ключом.';

-- ------------------------------------------------------------------------ теги

drop table item_tags;

create table item_tags (
    item_id   uuid  not null references items (id) on delete cascade,
    tag_bidx  text  not null,
    tag_enc   bytea not null,
    primary key (item_id, tag_bidx)
);

create index item_tags_bidx_idx on item_tags (tag_bidx);

-- ------------------------------------------------------------------ чек-листы

alter table checklist_items drop column text;
alter table checklist_items add column text_enc bytea not null;

-- ------------------------------------------------------------------- вложения
-- Имя файла бывает выразительнее содержимого: «справка_для_банка.pdf».

alter table attachments drop column filename;
alter table attachments add column filename_enc bytea not null;

-- ------------------------------------------------------------ лента календаря
-- Токен ленты — такой же секрет, как токен устройства, и хранится так же: хешем.

-- Старые открытые токены всё равно пришлось бы выпускать заново.
delete from calendar_feeds;
drop index if exists calendar_feeds_token_key;
alter table calendar_feeds drop column token;
alter table calendar_feeds add column token_hash text not null;
create unique index calendar_feeds_token_key on calendar_feeds (token_hash);
