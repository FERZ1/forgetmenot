-- Этап 2: синхронизация устройств.

-- Отпечаток экземпляра базы. Устройство помнит, с каким экземпляром
-- синхронизировалось; если базу подняли заново (потеряли, восстановили из
-- старой копии и выполнили `reset-sync`), отпечаток другой — и устройства
-- заново выгружают свои полные копии вместо того, чтобы молча разойтись
-- с сервером.
create table server_meta (
    key   text primary key,
    value text not null
);

insert into server_meta (key, value) values ('instance_id', gen_random_uuid()::text);

-- Реакция на звонок относится к конкретному срабатыванию: по его моменту
-- остальные устройства понимают, какой именно звонок гасить.
alter table reminder_acks add column fire_at timestamptz;

create index reminder_acks_fire_idx on reminder_acks (item_id, fire_at);

-- Выдача изменений идёт по времени изменения записи.
create index items_sync_idx on items (user_id, updated_at, id);
create index change_log_deleted_idx on change_log (user_id, at) where op = 'delete';
