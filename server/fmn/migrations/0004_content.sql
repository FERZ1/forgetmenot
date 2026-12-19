-- Этап 4: категории, теги, чек-листы и вложения в синхронизации.
--
-- Категории становятся такой же синхронизируемой сущностью, как записи:
-- id приходит с устройства (категорию можно завести без связи), у каждой
-- правки — ревизия и момент. Список категорий у пользователя один на все
-- устройства, поэтому рядом с ним — счётчик версии: по нему устройство
-- понимает, что список поменялся и его пора забрать заново.

alter table categories add column updated_at        timestamptz not null default now();
alter table categories add column rev               bigint      not null default 1;
alter table categories add column updated_by_device uuid references devices (id) on delete set null;

create trigger categories_bump_revision
    before update on categories
    for each row
    execute function bump_revision();

alter table users add column categories_version bigint not null default 0;

-- До этапа 4 категории заводила только команда create-user — по четыре
-- стартовых на пользователя; клиенты их не видели и назначать не могли.
-- Владелец решил заводить категории сам (18.12.2026), поэтому стартовые,
-- которыми никто не воспользовался, убираются. Категория, к которой привязана
-- хоть одна запись, остаётся.
delete from categories c
 where not exists (select 1 from item_categories ic where ic.category_id = c.id);

-- Пункты чек-листа и вложения приходят с устройства со своими id (значение по
-- умолчанию остаётся для вставок мимо синхронизации): так пункт, отмеченный на
-- телефоне, и тот же пункт, переименованный на ПК, остаются одним пунктом.
--
-- Описание вложения (имя, тип, размер, отпечаток содержимого) приходит вместе
-- с записью, само содержимое — отдельным запросом. Пока содержимое не
-- загружено, uploaded_at пуст: остальные устройства видят файл в карточке,
-- но скачать его ещё не могут.
--
-- Отпечаток sha256 хранится зашифрованным, как и имя файла: открытый отпечаток
-- позволил бы по базе проверить, есть ли у человека конкретный известный файл.
alter table attachments add column sha256_enc  bytea;
alter table attachments add column uploaded_at timestamptz;

create index attachments_pending_idx on attachments (item_id) where uploaded_at is null;
