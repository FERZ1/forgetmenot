-- forgetmenot · проверка схемы на живом PostgreSQL (после всех миграций)
-- Запуск:
--   psql -v ON_ERROR_STOP=1 -d fmn_test -f fmn/migrations/0001_init.sql
--   psql -v ON_ERROR_STOP=1 -d fmn_test -f fmn/migrations/0002_encryption.sql
--   psql -v ON_ERROR_STOP=1 -d fmn_test -f fmn/migrations/0003_sync.sql
--   psql -v ON_ERROR_STOP=1 -d fmn_test -f tests/schema_test.sql
-- Любая непройденная проверка роняет скрипт с ошибкой.
--
-- Шифрование здесь не проверяется — это делают tests/test_crypto.py и
-- интеграционные проверки. Вместо шифротекста подставляются произвольные байты:
-- проверяются ограничения, триггеры и каскады самой базы.

\set ON_ERROR_STOP on
\timing off

do $$
declare
    u_id      uuid;
    c_work    uuid := gen_random_uuid();
    c_shop    uuid := gen_random_uuid();
    i_id      uuid := gen_random_uuid();
    sub_id    uuid := gen_random_uuid();
    note_id   uuid := gen_random_uuid();
    d_id      uuid;
    got_rev   bigint;
    got_upd   timestamptz;
    old_upd   timestamptz;
    n         integer;
    raised    boolean;
    blob      bytea := '\x01aabbccdd'::bytea;
begin
    raise notice '--- подготовка ---';

    insert into users (login, password_hash, display_name)
         values ('ColdPipa', 'scrypt$dummy', 'Хозяин')
      returning id into u_id;

    insert into devices (user_id, name, platform, token_hash, expires_at)
         values (u_id, 'Samsung S23+', 'android', 'hash-1', now() + interval '90 days')
      returning id into d_id;

    insert into categories (id, user_id, name_enc, name_bidx, color)
         values (c_work, u_id, blob, 'bidx-work', '#2F5FC4'),
                (c_shop, u_id, blob, 'bidx-shop', '#D9A422');

    -- 1 ----------------------------------------------------------------------
    raise notice '1. в базе не осталось колонок с открытым содержимым';
    select count(*) into n
      from information_schema.columns
     where table_schema = 'public'
       and (table_name, column_name) in (
             ('items', 'title'), ('items', 'body'), ('items', 'recurrence'), ('items', 'search'),
             ('categories', 'name'), ('item_tags', 'tag'), ('checklist_items', 'text'),
             ('attachments', 'filename'), ('login_attempts', 'login'), ('calendar_feeds', 'token'));
    if n <> 0 then
        raise exception 'ПРОВАЛ: найдено % колонок с открытым содержимым', n;
    end if;

    -- 2 ----------------------------------------------------------------------
    raise notice '2. логин нечувствителен к регистру';
    raised := false;
    begin
        insert into users (login, password_hash) values ('coldpipa', 'x');
    exception when unique_violation then
        raised := true;
    end;
    if not raised then
        raise exception 'ПРОВАЛ: «coldpipa» и «ColdPipa» создались как разные пользователи';
    end if;

    -- 3 ----------------------------------------------------------------------
    raise notice '3. категория уникальна по слепому индексу, а не по шифротексту';
    raised := false;
    begin
        insert into categories (user_id, name_enc, name_bidx) values (u_id, '\x01ffff'::bytea, 'bidx-shop');
    exception when unique_violation then
        raised := true;
    end;
    if not raised then
        raise exception 'ПРОВАЛ: вторая категория с тем же индексом прошла в базу';
    end if;

    -- 4 ----------------------------------------------------------------------
    raise notice '4. запись создаётся, ревизия стартует с единицы';
    insert into items (id, user_id, payload, deadline_at, priority, updated_by_device)
         values (i_id, u_id, blob, now() + interval '3 hours', 'high', d_id);
    select rev, updated_at into got_rev, old_upd from items where id = i_id;
    if got_rev <> 1 then
        raise exception 'ПРОВАЛ: стартовая ревизия = %, ожидалась 1', got_rev;
    end if;

    -- 5 ----------------------------------------------------------------------
    raise notice '5. триггер поднимает ревизию и время при изменении';
    perform pg_sleep(0.05);
    update items set payload = '\x01eeee'::bytea where id = i_id;
    select rev, updated_at into got_rev, got_upd from items where id = i_id;
    if got_rev <> 2 or got_upd <= old_upd then
        raise exception 'ПРОВАЛ: ревизия % и время не сдвинулись как надо', got_rev;
    end if;

    -- 6 ----------------------------------------------------------------------
    raise notice '6. журнал изменений пишется сам и помнит устройство';
    select count(*) into n from change_log where entity_id = i_id and device_id = d_id;
    if n <> 2 then
        raise exception 'ПРОВАЛ: в журнале % записей с устройством, ожидалось 2', n;
    end if;

    -- 7 ----------------------------------------------------------------------
    raise notice '7. у подзадачи не может быть своего срока';
    raised := false;
    begin
        insert into items (id, user_id, payload, parent_id, deadline_at, reminders)
             values (sub_id, u_id, blob, i_id, now() + interval '1 hour', '{}');
    exception when check_violation then
        raised := true;
    end;
    if not raised then
        raise exception 'ПРОВАЛ: подзадача со сроком прошла в базу';
    end if;
    insert into items (id, user_id, payload, parent_id, reminders) values (sub_id, u_id, blob, i_id, '{}');

    -- 8 ----------------------------------------------------------------------
    raise notice '8. заметка без срока не может ждать напоминаний';
    raised := false;
    begin
        insert into items (id, user_id, payload, reminders) values (gen_random_uuid(), u_id, blob, '{60,15,0}');
    exception when check_violation then
        raised := true;
    end;
    if not raised then
        raise exception 'ПРОВАЛ: заметка без срока получила напоминания';
    end if;
    insert into items (id, user_id, payload, reminders) values (note_id, u_id, blob, '{}');

    -- 9 ----------------------------------------------------------------------
    raise notice '9. вложение больше 25 МБ не принимается';
    raised := false;
    begin
        insert into attachments (item_id, filename_enc, size_bytes, storage_key)
             values (i_id, blob, 26214401, 'k1');
    exception when check_violation then
        raised := true;
    end;
    if not raised then
        raise exception 'ПРОВАЛ: вложение сверх лимита прошло';
    end if;
    insert into attachments (item_id, filename_enc, mime, size_bytes, storage_key)
         values (i_id, blob, 'application/pdf', 204800, 'k2');

    -- 10 ---------------------------------------------------------------------
    raise notice '10. тег на записи один на слепой индекс, подсказка по категории работает';
    insert into item_categories (item_id, category_id) values (i_id, c_shop), (i_id, c_work);
    insert into item_tags (item_id, tag_bidx, tag_enc) values (i_id, 'bidx-pc', blob), (i_id, 'bidx-client', blob);
    insert into item_tags (item_id, tag_bidx, tag_enc) values (note_id, 'bidx-pc', blob);
    raised := false;
    begin
        insert into item_tags (item_id, tag_bidx, tag_enc) values (i_id, 'bidx-pc', '\x01ffff'::bytea);
    exception when unique_violation then
        raised := true;
    end;
    if not raised then
        raise exception 'ПРОВАЛ: один и тот же тег записался на задачу дважды';
    end if;
    select count(*) into n
      from item_tags t join item_categories ic on ic.item_id = t.item_id
     where ic.category_id = c_shop;
    if n <> 2 then
        raise exception 'ПРОВАЛ: в категории найдено % тегов, ожидалось 2', n;
    end if;

    -- 11 ---------------------------------------------------------------------
    raise notice '11. переход «запланирована» → «в работе» по московскому времени';
    -- Срок задаётся от московской даты, а не «через N часов»: вечером
    -- now() + 3 часа — это уже завтра по Москве, и проверка падала бы
    -- в зависимости от времени запуска.
    update items
       set status = 'planned',
           deadline_at = ((now() at time zone 'Europe/Moscow')::date + time '23:59') at time zone 'Europe/Moscow'
     where id = i_id;
    update items set status = 'active'
     where user_id = u_id and status = 'planned' and deadline_at is not null
       and (deadline_at at time zone 'Europe/Moscow')::date <= (now() at time zone 'Europe/Moscow')::date;
    select count(*) into n from items where id = i_id and status = 'active';
    if n <> 1 then
        raise exception 'ПРОВАЛ: задача с сегодняшним сроком не перешла в работу';
    end if;
    -- И обратное: срок завтра по Москве — задача ещё ждёт своего дня.
    update items
       set status = 'planned',
           deadline_at = ((now() at time zone 'Europe/Moscow')::date + 1 + time '00:30') at time zone 'Europe/Moscow'
     where id = i_id;
    update items set status = 'active'
     where user_id = u_id and status = 'planned' and deadline_at is not null
       and (deadline_at at time zone 'Europe/Moscow')::date <= (now() at time zone 'Europe/Moscow')::date;
    select count(*) into n from items where id = i_id and status = 'planned';
    if n <> 1 then
        raise exception 'ПРОВАЛ: задача со сроком на завтра перешла в работу раньше времени';
    end if;
    select count(*) into n from items where id = note_id and status = 'planned';
    if n <> 1 then
        raise exception 'ПРОВАЛ: заметку без срока зачем-то тронули';
    end if;

    -- 12 ---------------------------------------------------------------------
    raise notice '12. корзина: удаление помечает, чистка забирает через 30 дней';
    update items set deleted_at = now() - interval '10 days' where id = note_id;
    delete from items where deleted_at < now() - interval '30 days';
    select count(*) into n from items where id = note_id;
    if n <> 1 then
        raise exception 'ПРОВАЛ: десятидневная запись вычистилась раньше срока';
    end if;
    update items set deleted_at = now() - interval '31 days' where id = note_id;
    delete from items where deleted_at < now() - interval '30 days';
    select count(*) into n from items where id = note_id;
    if n <> 0 then
        raise exception 'ПРОВАЛ: просроченная запись осталась в корзине';
    end if;

    -- 13 ---------------------------------------------------------------------
    raise notice '13. удаление задачи забирает подзадачи, вложения, теги и связи';
    delete from items where id = i_id;
    select count(*) into n from items where id = sub_id;
    if n <> 0 then raise exception 'ПРОВАЛ: подзадача пережила родителя'; end if;
    select count(*) into n from attachments where item_id = i_id;
    if n <> 0 then raise exception 'ПРОВАЛ: вложение осталось сиротой'; end if;
    select count(*) into n from item_tags where item_id = i_id;
    if n <> 0 then raise exception 'ПРОВАЛ: теги остались сиротами'; end if;

    -- 14 ---------------------------------------------------------------------
    raise notice '14. категория удаляется, задачи остаются';
    insert into items (id, user_id, payload, reminders) values (gen_random_uuid(), u_id, blob, '{}');
    delete from categories where id = c_shop;
    select count(*) into n from items where user_id = u_id;
    if n = 0 then
        raise exception 'ПРОВАЛ: удаление категории унесло задачи';
    end if;

    -- 15 ---------------------------------------------------------------------
    raise notice '15. у устройства обязателен срок жизни токена';
    raised := false;
    begin
        insert into devices (user_id, token_hash) values (u_id, 'hash-без-срока');
    exception when not_null_violation then
        raised := true;
    end;
    if not raised then
        raise exception 'ПРОВАЛ: устройство без срока жизни токена прошло в базу';
    end if;

    -- 16 ---------------------------------------------------------------------
    raise notice '16. у экземпляра базы есть отпечаток, у реакции на звонок — момент срабатывания';
    select count(*) into n from server_meta where key = 'instance_id' and length(value) = 36;
    if n <> 1 then
        raise exception 'ПРОВАЛ: нет отпечатка экземпляра базы';
    end if;
    select count(*) into n from information_schema.columns
     where table_name = 'reminder_acks' and column_name = 'fire_at';
    if n <> 1 then
        raise exception 'ПРОВАЛ: у реакций на звонок нет момента срабатывания';
    end if;

    -- 17 ---------------------------------------------------------------------
    raise notice '17. правка категории растит её ревизию, отпечаток вложения — только зашифрованным';
    insert into categories (id, user_id, name_enc, name_bidx) values (gen_random_uuid(), u_id, '\x01aa'::bytea, 'bidx-17')
      returning id into c_shop;
    update categories set color = '#E3B848' where id = c_shop;
    select rev into n from categories where id = c_shop;
    if n <> 2 then
        raise exception 'ПРОВАЛ: ревизия категории не выросла (%)', n;
    end if;
    select count(*) into n from information_schema.columns
     where table_name = 'attachments' and column_name = 'sha256';
    if n <> 0 then
        raise exception 'ПРОВАЛ: отпечаток вложения лежит открытым текстом';
    end if;
    select count(*) into n from information_schema.columns
     where table_name = 'attachments' and column_name = 'sha256_enc' and data_type = 'bytea';
    if n <> 1 then
        raise exception 'ПРОВАЛ: нет зашифрованного отпечатка вложения';
    end if;

    -- 18 ---------------------------------------------------------------------
    raise notice '18. Telegram: одно напоминание — одно сообщение, даже без записи; токен — только шифротекстом';
    insert into telegram_links (user_id, chat_id) values (u_id, 42);
    insert into telegram_sent (user_id, item_id, kind, fire_at, chat_id)
         values (u_id, null, 'summary', '2026-12-21 00:00+03', 42);
    insert into telegram_sent (user_id, item_id, kind, fire_at, chat_id)
         values (u_id, null, 'summary', '2026-12-21 00:00+03', 42)
    on conflict do nothing;
    select count(*) into n from telegram_sent where user_id = u_id and kind = 'summary';
    if n <> 1 then
        raise exception 'ПРОВАЛ: сводка за один день записалась дважды (%)', n;
    end if;
    raised := false;
    begin
        insert into telegram_sent (user_id, item_id, kind, fire_at, chat_id)
             values (u_id, null, 'spam', now(), 42);
    exception when check_violation then
        raised := true;
    end;
    if not raised then
        raise exception 'ПРОВАЛ: неизвестный вид сообщения прошёл в базу';
    end if;
    select count(*) into n from information_schema.columns
     where table_name = 'telegram_bot' and column_name = 'token';
    if n <> 0 then
        raise exception 'ПРОВАЛ: токен бота лежит открытым текстом';
    end if;

    -- 19 ---------------------------------------------------------------------
    raise notice '19. ИИ: один запрос записи — одна строка очереди; удалили запись — ушла и очередь';
    insert into items (id, user_id, payload, reminders) values (gen_random_uuid(), u_id, blob, '{}')
      returning id into d_id;
    insert into ai_jobs (user_id, item_id, request_id, provider)
         values (u_id, d_id, '00000000-0000-4000-8000-000000000019', 'home');
    insert into ai_jobs (user_id, item_id, request_id, provider)
         values (u_id, d_id, '00000000-0000-4000-8000-000000000019', 'home')
    on conflict do nothing;
    select count(*) into n from ai_jobs where item_id = d_id;
    if n <> 1 then
        raise exception 'ПРОВАЛ: один запрос попал в очередь дважды (%)', n;
    end if;
    raised := false;
    begin
        insert into ai_jobs (user_id, item_id, request_id, provider)
             values (u_id, d_id, gen_random_uuid(), 'openai-proxy');
    exception when check_violation then
        raised := true;
    end;
    if not raised then
        raise exception 'ПРОВАЛ: неизвестный провайдер ИИ прошёл в базу';
    end if;
    insert into telegram_sent (user_id, item_id, kind, fire_at, chat_id) values (u_id, d_id, 'ai', now(), 42);
    delete from items where id = d_id;
    select count(*) into n from ai_jobs where item_id = d_id;
    if n <> 0 then
        raise exception 'ПРОВАЛ: очередь ИИ пережила удалённую запись';
    end if;
    select count(*) into n from information_schema.columns
     where table_name = 'ai_providers' and column_name in ('key', 'api_key', 'base_url', 'model');
    if n <> 0 then
        raise exception 'ПРОВАЛ: ключ или адрес провайдера ИИ лежит открытым текстом';
    end if;
    select count(*) into n from information_schema.columns
     where table_name = 'ai_jobs' and column_name in ('prompt', 'answer', 'text');
    if n <> 0 then
        raise exception 'ПРОВАЛ: в очереди ИИ есть тексты';
    end if;

    -- 20 ---------------------------------------------------------------------
    raise notice '20. Выпуски: токен выкладки один и только хешем; Windows — только с подписью';
    insert into release_upload (token_hash) values ('hash-of-release-token');
    raised := false;
    begin
        insert into release_upload (id, token_hash) values (2, 'second');
    exception when check_violation then
        raised := true;
    end;
    if not raised then
        raise exception 'ПРОВАЛ: второй токен выкладки прошёл в базу';
    end if;
    select count(*) into n from information_schema.columns
     where table_name = 'release_upload' and column_name = 'token';
    if n <> 0 then
        raise exception 'ПРОВАЛ: токен выкладки лежит открытым текстом';
    end if;
    insert into releases (platform, build, version, file_name, size_bytes, sha256)
         values ('android', 412, '0.9.0', '412-0123456789abcdef.apk', 1000, repeat('a', 64));
    raised := false;
    begin
        insert into releases (platform, build, version, file_name, size_bytes, sha256)
             values ('windows', 415, '0.9.0', '415-0123456789abcdef.exe', 1000, repeat('b', 64));
    exception when check_violation then
        raised := true;
    end;
    if not raised then
        raise exception 'ПРОВАЛ: обновление для Windows без подписи прошло в базу';
    end if;
    raised := false;
    begin
        insert into releases (platform, build, version, file_name, size_bytes, sha256)
             values ('android', 413, '0.9.0', '../../etc/passwd', 1000, repeat('c', 64));
    exception when check_violation then
        raised := true;
    end;
    if not raised then
        raise exception 'ПРОВАЛ: путь вместо имени файла выпуска прошёл в базу';
    end if;
    raised := false;
    begin
        insert into releases (platform, build, version, file_name, size_bytes, sha256)
             values ('android', 414, '0.9', '414-0123456789abcdef.apk', 1000, repeat('d', 64));
    exception when check_violation then
        raised := true;
    end;
    if not raised then
        raise exception 'ПРОВАЛ: версия не из трёх чисел прошла в базу';
    end if;

    raise notice '=== все 20 проверок схемы пройдены ===';
end $$;
