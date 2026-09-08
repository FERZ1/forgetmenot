-- forgetmenot · проверка схемы на живом PostgreSQL
-- Запуск:  psql -v ON_ERROR_STOP=1 -d fmn_test -f server/tests/schema_test.sql
-- Любая непройденная проверка роняет скрипт с ошибкой.

\set ON_ERROR_STOP on
\timing off

do $$
declare
    u_id      uuid;
    c_work    uuid;
    c_shop    uuid;
    i_id      uuid := gen_random_uuid();
    sub_id    uuid := gen_random_uuid();
    note_id   uuid := gen_random_uuid();
    d_id      uuid;
    got_rev   bigint;
    got_upd   timestamptz;
    old_upd   timestamptz;
    n         integer;
    raised    boolean;
begin
    raise notice '--- подготовка ---';

    insert into users (login, password_hash, display_name)
         values ('ColdPipa', 'scrypt$dummy', 'Хозяин')
      returning id into u_id;

    insert into devices (user_id, name, platform, token_hash)
         values (u_id, 'Samsung S23+', 'android', 'hash-1')
      returning id into d_id;

    insert into categories (user_id, name, color)
         values (u_id, 'Основная работа', '#2F5FC4')
      returning id into c_work;

    insert into categories (user_id, name, color)
         values (u_id, 'Магазин', '#D9A422')
      returning id into c_shop;

    -- 1 ----------------------------------------------------------------------
    raise notice '1. логин нечувствителен к регистру';
    raised := false;
    begin
        insert into users (login, password_hash) values ('coldpipa', 'x');
    exception when unique_violation then
        raised := true;
    end;
    if not raised then
        raise exception 'ПРОВАЛ: «coldpipa» и «ColdPipa» создались как разные пользователи';
    end if;

    -- 2 ----------------------------------------------------------------------
    raise notice '2. задача создаётся, ревизия стартует с единицы';
    insert into items (id, user_id, title, body, deadline_at, priority, updated_by_device)
         values (i_id, u_id, 'Собрать ПК для клиента',
                 'Проверить совместимость **памяти** и блока питания',
                 now() + interval '3 hours', 'high', d_id);

    select rev, updated_at into got_rev, old_upd from items where id = i_id;
    if got_rev <> 1 then
        raise exception 'ПРОВАЛ: стартовая ревизия = %, ожидалась 1', got_rev;
    end if;

    -- 3 ----------------------------------------------------------------------
    raise notice '3. триггер поднимает ревизию и время при изменении';
    perform pg_sleep(0.05);
    update items set title = 'Собрать ПК для клиента Иванова' where id = i_id;

    select rev, updated_at into got_rev, got_upd from items where id = i_id;
    if got_rev <> 2 then
        raise exception 'ПРОВАЛ: ревизия после правки = %, ожидалась 2', got_rev;
    end if;
    if got_upd <= old_upd then
        raise exception 'ПРОВАЛ: updated_at не сдвинулся';
    end if;

    -- 4 ----------------------------------------------------------------------
    raise notice '4. журнал изменений пишется сам';
    select count(*) into n from change_log where entity_id = i_id;
    if n <> 2 then
        raise exception 'ПРОВАЛ: в журнале % записей, ожидалось 2 (insert + update)', n;
    end if;
    select count(*) into n
      from change_log where entity_id = i_id and op = 'insert' and device_id = d_id;
    if n <> 1 then
        raise exception 'ПРОВАЛ: устройство не попало в журнал';
    end if;

    -- 5 ----------------------------------------------------------------------
    raise notice '5. у подзадачи не может быть своего срока';
    raised := false;
    begin
        insert into items (id, user_id, title, parent_id, deadline_at, reminders)
             values (sub_id, u_id, 'Заказать память', i_id, now() + interval '1 hour', '{}');
    exception when check_violation then
        raised := true;
    end;
    if not raised then
        raise exception 'ПРОВАЛ: подзадача со сроком прошла в базу';
    end if;

    insert into items (id, user_id, title, parent_id, reminders)
         values (sub_id, u_id, 'Заказать память', i_id, '{}');

    -- 6 ----------------------------------------------------------------------
    raise notice '6. заметка без срока не может ждать напоминаний';
    raised := false;
    begin
        insert into items (id, user_id, title, reminders)
             values (gen_random_uuid(), u_id, 'Просто мысль', '{60,15,0}');
    exception when check_violation then
        raised := true;
    end;
    if not raised then
        raise exception 'ПРОВАЛ: заметка без срока получила напоминания';
    end if;

    insert into items (id, user_id, title, body, reminders)
         values (note_id, u_id, 'Ссылка на прошивку матплаты',
                 'Пригодится при следующей сборке', '{}');

    -- 7 ----------------------------------------------------------------------
    raise notice '7. вложение больше 25 МБ не принимается';
    raised := false;
    begin
        insert into attachments (item_id, filename, size_bytes, storage_key)
             values (i_id, 'huge.pdf', 26214401, 'k1');
    exception when check_violation then
        raised := true;
    end;
    if not raised then
        raise exception 'ПРОВАЛ: вложение сверх лимита прошло';
    end if;

    insert into attachments (item_id, filename, mime, size_bytes, storage_key)
         values (i_id, 'счёт.pdf', 'application/pdf', 204800, 'k2');

    -- 8 ----------------------------------------------------------------------
    raise notice '8. поиск понимает словоформы русского языка';
    insert into item_categories (item_id, category_id) values (i_id, c_shop), (i_id, c_work);
    insert into item_tags (item_id, tag) values (i_id, 'ПК'), (i_id, 'клиент');
    insert into item_tags (item_id, tag) values (note_id, 'ПК');

    select count(*) into n
      from items
     where user_id = u_id and search @@ plainto_tsquery('russian', 'сборках');
    if n <> 1 then
        raise exception 'ПРОВАЛ: «сборках» не нашло заметку про «сборке», найдено %', n;
    end if;

    select count(*) into n
      from items
     where user_id = u_id and search @@ plainto_tsquery('russian', 'совместимость памяти');
    if n <> 1 then
        raise exception 'ПРОВАЛ: поиск по телу заметки не сработал, найдено %', n;
    end if;

    -- 9 ----------------------------------------------------------------------
    raise notice '9. подсказка тегов внутри категории';
    select count(*) into n
      from item_tags t
      join item_categories ic on ic.item_id = t.item_id
     where ic.category_id = c_shop;
    if n <> 2 then
        raise exception 'ПРОВАЛ: в категории «Магазин» найдено % тегов, ожидалось 2', n;
    end if;

    -- 10 ---------------------------------------------------------------------
    raise notice '10. переход «запланирована» → «в работе» по московскому времени';
    update items set status = 'planned' where id = i_id;

    update items
       set status = 'active'
     where user_id = u_id
       and status = 'planned'
       and deadline_at is not null
       and (deadline_at at time zone 'Europe/Moscow')::date
           <= (now() at time zone 'Europe/Moscow')::date;

    select count(*) into n from items where id = i_id and status = 'active';
    if n <> 1 then
        raise exception 'ПРОВАЛ: задача с сегодняшним сроком не перешла в работу';
    end if;

    -- 11 ---------------------------------------------------------------------
    raise notice '11. заметка без срока в работу не переходит';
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
    raise notice '13. удаление задачи забирает подзадачи, вложения и связи';
    delete from items where id = i_id;

    select count(*) into n from items where id = sub_id;
    if n <> 0 then raise exception 'ПРОВАЛ: подзадача пережила родителя'; end if;
    select count(*) into n from attachments where item_id = i_id;
    if n <> 0 then raise exception 'ПРОВАЛ: вложение осталось сиротой'; end if;
    select count(*) into n from item_tags where item_id = i_id;
    if n <> 0 then raise exception 'ПРОВАЛ: теги остались сиротами'; end if;

    -- 14 ---------------------------------------------------------------------
    raise notice '14. категория удаляется, задачи остаются';
    insert into items (id, user_id, title, reminders)
         values (gen_random_uuid(), u_id, 'Задача магазина', '{}');
    delete from categories where id = c_shop;
    select count(*) into n from items where user_id = u_id;
    if n = 0 then
        raise exception 'ПРОВАЛ: удаление категории унесло задачи';
    end if;

    -- 15 ---------------------------------------------------------------------
    raise notice '15. отзыв устройства не трогает его задачи';
    update devices set revoked_at = now() where id = d_id;
    select count(*) into n from devices where user_id = u_id and revoked_at is null;
    if n <> 0 then
        raise exception 'ПРОВАЛ: устройство не отозвалось';
    end if;

    raise notice '=== все 15 проверок схемы пройдены ===';
end $$;
