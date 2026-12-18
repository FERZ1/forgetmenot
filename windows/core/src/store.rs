//! Хранилище на компьютере — SQLite в папке приложения. Те же таблицы, что
//! на телефоне: записи с ревизией сервера и отметкой «изменено здесь», базы
//! для слияния, конфликты, удаления навсегда и реакции на звонок, ещё не
//! отправленные на сервер, и простые настройки «ключ — значение».

use std::path::Path;
use std::sync::{Mutex, MutexGuard};

use rusqlite::{params, Connection, OptionalExtension, Row};

use crate::model::{Item, ItemRow, Priority, Status};

pub type Result<T> = std::result::Result<T, rusqlite::Error>;

const SCHEMA: &str = "
create table if not exists items (
    id           text primary key,
    title        text    not null,
    body         text    not null,
    deadline_at  integer,
    status       text    not null,
    priority     text    not null,
    reminders    text    not null,
    created_at   integer not null,
    updated_at   integer not null,
    completed_at integer,
    deleted_at   integer,
    snooze_at    integer,
    rev          integer not null default 0,
    dirty        integer not null default 1
);
create index if not exists items_dirty_idx on items (dirty, updated_at);
create table if not exists bases     (id text primary key, json text not null);
create table if not exists conflicts (id text primary key, server_json text, detail text, at integer not null);
create table if not exists deletions (id text primary key, base_rev integer not null, at integer not null);
create table if not exists acks (
    seq          integer primary key autoincrement,
    item_id      text    not null,
    fire_at      integer not null,
    offset_min   integer not null,
    action       text    not null,
    snooze_until integer,
    acted_at     integer not null
);
create table if not exists kv (key text primary key, value text not null);
";

#[derive(Clone, Debug, PartialEq)]
pub struct Conflict {
    pub id: String,
    /// Пусто — запись удалили навсегда на другом устройстве.
    pub server_json: Option<String>,
    pub detail: Option<String>,
    pub at: i64,
}

#[derive(Clone, Debug, PartialEq)]
pub struct Deletion {
    pub id: String,
    pub base_rev: i64,
    pub at: i64,
}

#[derive(Clone, Debug, PartialEq)]
pub struct Ack {
    pub seq: i64,
    pub item_id: String,
    pub fire_at: i64,
    pub offset_min: i32,
    pub action: String,
    pub snooze_until: Option<i64>,
    pub acted_at: i64,
}

pub struct Store {
    conn: Mutex<Connection>,
}

fn reminders_text(reminders: &[i32]) -> String {
    reminders.iter().map(|r| r.to_string()).collect::<Vec<_>>().join(",")
}

pub fn parse_reminders(text: &str) -> Vec<i32> {
    text.split(',').filter_map(|part| part.trim().parse().ok()).collect()
}

fn row_to_item(row: &Row<'_>) -> rusqlite::Result<ItemRow> {
    Ok(ItemRow {
        item: Item {
            id: row.get("id")?,
            title: row.get("title")?,
            body: row.get("body")?,
            deadline_at: row.get("deadline_at")?,
            status: Status::from_wire(&row.get::<_, String>("status")?),
            priority: Priority::from_wire(&row.get::<_, String>("priority")?),
            reminders: parse_reminders(&row.get::<_, String>("reminders")?),
            created_at: row.get("created_at")?,
            updated_at: row.get("updated_at")?,
            completed_at: row.get("completed_at")?,
            deleted_at: row.get("deleted_at")?,
            snooze_at: row.get("snooze_at")?,
        },
        rev: row.get("rev")?,
        dirty: row.get::<_, i64>("dirty")? != 0,
    })
}

impl Store {
    pub fn open(path: &Path) -> Result<Store> {
        let conn = Connection::open(path)?;
        Self::init(conn)
    }

    /// База в памяти — для проверок.
    pub fn in_memory() -> Result<Store> {
        Self::init(Connection::open_in_memory()?)
    }

    fn init(conn: Connection) -> Result<Store> {
        // WAL переживает внезапное выключение компьютера без порчи базы.
        let _mode: String = conn.query_row("pragma journal_mode = wal", [], |r| r.get(0))?;
        conn.execute_batch("pragma synchronous = normal; pragma foreign_keys = on;")?;
        conn.execute_batch(SCHEMA)?;
        Ok(Store { conn: Mutex::new(conn) })
    }

    fn db(&self) -> MutexGuard<'_, Connection> {
        // Паника в другом потоке не должна навсегда закрыть доступ к задачам.
        self.conn.lock().unwrap_or_else(|poisoned| poisoned.into_inner())
    }

    // ------------------------------------------------------------------ записи

    pub fn all(&self) -> Result<Vec<ItemRow>> {
        let db = self.db();
        let mut stmt = db.prepare("select * from items")?;
        let rows = stmt.query_map([], row_to_item)?.collect();
        rows
    }

    pub fn get(&self, id: &str) -> Result<Option<ItemRow>> {
        self.db().query_row("select * from items where id = ?1", [id], row_to_item).optional()
    }

    /// Всё, что может зазвонить: открытые задачи со сроком или с отложенным повтором.
    pub fn schedulable(&self) -> Result<Vec<Item>> {
        let db = self.db();
        let mut stmt = db.prepare(
            "select * from items where deleted_at is null and status in ('planned', 'active')
               and (deadline_at is not null or snooze_at is not null)",
        )?;
        let rows = stmt.query_map([], row_to_item)?.map(|r| r.map(|row| row.item)).collect();
        rows
    }

    pub fn upsert(&self, row: &ItemRow) -> Result<()> {
        let i = &row.item;
        self.db().execute(
            "insert into items (id, title, body, deadline_at, status, priority, reminders, created_at,
                                updated_at, completed_at, deleted_at, snooze_at, rev, dirty)
             values (?1, ?2, ?3, ?4, ?5, ?6, ?7, ?8, ?9, ?10, ?11, ?12, ?13, ?14)
             on conflict (id) do update set
                title = excluded.title, body = excluded.body, deadline_at = excluded.deadline_at,
                status = excluded.status, priority = excluded.priority, reminders = excluded.reminders,
                created_at = excluded.created_at, updated_at = excluded.updated_at,
                completed_at = excluded.completed_at, deleted_at = excluded.deleted_at,
                snooze_at = excluded.snooze_at, rev = excluded.rev, dirty = excluded.dirty",
            params![
                i.id,
                i.title,
                i.body,
                i.deadline_at,
                i.status.wire(),
                i.priority.wire(),
                reminders_text(&i.reminders),
                i.created_at,
                i.updated_at,
                i.completed_at,
                i.deleted_at,
                i.snooze_at,
                row.rev,
                row.dirty as i64,
            ],
        )?;
        Ok(())
    }

    pub fn delete(&self, id: &str) -> Result<()> {
        self.db().execute("delete from items where id = ?1", [id])?;
        Ok(())
    }

    pub fn purge_trash(&self, before: i64) -> Result<usize> {
        self.db().execute("delete from items where deleted_at is not null and deleted_at < ?1", [before])
    }

    pub fn trash_ids(&self) -> Result<Vec<String>> {
        let db = self.db();
        let mut stmt = db.prepare("select id from items where deleted_at is not null")?;
        let ids = stmt.query_map([], |r| r.get(0))?.collect();
        ids
    }

    /// Изменённое здесь и ещё не отправленное, старое — первым.
    pub fn dirty(&self, limit: usize) -> Result<Vec<ItemRow>> {
        let db = self.db();
        let mut stmt = db.prepare("select * from items where dirty = 1 order by updated_at limit ?1")?;
        let rows = stmt.query_map([limit as i64], row_to_item)?.collect();
        rows
    }

    pub fn dirty_count(&self) -> Result<i64> {
        self.db().query_row("select count(*) from items where dirty = 1", [], |r| r.get(0))
    }

    /// Сервер принял правку. Если запись успели поменять ещё раз, она остаётся неотправленной.
    pub fn mark_synced(&self, id: &str, rev: i64, updated_at: i64) -> Result<bool> {
        let changed = self.db().execute(
            "update items set rev = ?2, dirty = 0 where id = ?1 and updated_at = ?3",
            params![id, rev, updated_at],
        )?;
        Ok(changed > 0)
    }

    pub fn set_rev(&self, id: &str, rev: i64) -> Result<()> {
        self.db().execute("update items set rev = ?2 where id = ?1", params![id, rev])?;
        Ok(())
    }

    /// Всё своё — заново на выгрузку (сброс сервера, другая учётная запись).
    pub fn mark_all_for_upload(&self) -> Result<()> {
        self.db().execute("update items set dirty = 1, rev = 0", [])?;
        Ok(())
    }

    // ------------------------------------------------------------------- базы

    pub fn base(&self, id: &str) -> Result<Option<String>> {
        self.db().query_row("select json from bases where id = ?1", [id], |r| r.get(0)).optional()
    }

    pub fn put_base(&self, id: &str, json: &str) -> Result<()> {
        self.db().execute(
            "insert into bases (id, json) values (?1, ?2) on conflict (id) do update set json = excluded.json",
            params![id, json],
        )?;
        Ok(())
    }

    pub fn delete_base(&self, id: &str) -> Result<()> {
        self.db().execute("delete from bases where id = ?1", [id])?;
        Ok(())
    }

    pub fn clear_bases(&self) -> Result<()> {
        self.db().execute("delete from bases", [])?;
        Ok(())
    }

    // -------------------------------------------------------------- конфликты

    fn row_to_conflict(row: &Row<'_>) -> rusqlite::Result<Conflict> {
        Ok(Conflict { id: row.get(0)?, server_json: row.get(1)?, detail: row.get(2)?, at: row.get(3)? })
    }

    pub fn conflicts(&self) -> Result<Vec<Conflict>> {
        let db = self.db();
        let mut stmt = db.prepare("select id, server_json, detail, at from conflicts order by at")?;
        let rows = stmt.query_map([], Self::row_to_conflict)?.collect();
        rows
    }

    pub fn conflict(&self, id: &str) -> Result<Option<Conflict>> {
        self.db()
            .query_row("select id, server_json, detail, at from conflicts where id = ?1", [id], Self::row_to_conflict)
            .optional()
    }

    pub fn conflict_ids(&self) -> Result<Vec<String>> {
        Ok(self.conflicts()?.into_iter().map(|c| c.id).collect())
    }

    pub fn put_conflict(&self, c: &Conflict) -> Result<()> {
        self.db().execute(
            "insert into conflicts (id, server_json, detail, at) values (?1, ?2, ?3, ?4)
             on conflict (id) do update set server_json = excluded.server_json, detail = excluded.detail, at = excluded.at",
            params![c.id, c.server_json, c.detail, c.at],
        )?;
        Ok(())
    }

    pub fn delete_conflict(&self, id: &str) -> Result<()> {
        self.db().execute("delete from conflicts where id = ?1", [id])?;
        Ok(())
    }

    pub fn clear_conflicts(&self) -> Result<()> {
        self.db().execute("delete from conflicts", [])?;
        Ok(())
    }

    // -------------------------------------------------------------- удаления

    pub fn deletions(&self, limit: usize) -> Result<Vec<Deletion>> {
        let db = self.db();
        let mut stmt = db.prepare("select id, base_rev, at from deletions order by at limit ?1")?;
        let rows = stmt
            .query_map([limit as i64], |r| Ok(Deletion { id: r.get(0)?, base_rev: r.get(1)?, at: r.get(2)? }))?
            .collect();
        rows
    }

    pub fn deletion_ids(&self) -> Result<Vec<String>> {
        Ok(self.deletions(usize::MAX >> 1)?.into_iter().map(|d| d.id).collect())
    }

    pub fn put_deletion(&self, d: &Deletion) -> Result<()> {
        self.db().execute(
            "insert into deletions (id, base_rev, at) values (?1, ?2, ?3)
             on conflict (id) do update set base_rev = excluded.base_rev, at = excluded.at",
            params![d.id, d.base_rev, d.at],
        )?;
        Ok(())
    }

    pub fn delete_deletion(&self, id: &str) -> Result<()> {
        self.db().execute("delete from deletions where id = ?1", [id])?;
        Ok(())
    }

    pub fn deletion_count(&self) -> Result<i64> {
        self.db().query_row("select count(*) from deletions", [], |r| r.get(0))
    }

    pub fn clear_deletions(&self) -> Result<()> {
        self.db().execute("delete from deletions", [])?;
        Ok(())
    }

    // ------------------------------------------------------ реакции на звонок

    pub fn add_ack(&self, a: &Ack) -> Result<()> {
        self.db().execute(
            "insert into acks (item_id, fire_at, offset_min, action, snooze_until, acted_at)
             values (?1, ?2, ?3, ?4, ?5, ?6)",
            params![a.item_id, a.fire_at, a.offset_min, a.action, a.snooze_until, a.acted_at],
        )?;
        Ok(())
    }

    pub fn acks(&self, limit: usize) -> Result<Vec<Ack>> {
        let db = self.db();
        let mut stmt = db.prepare(
            "select seq, item_id, fire_at, offset_min, action, snooze_until, acted_at from acks order by seq limit ?1",
        )?;
        let rows = stmt
            .query_map([limit as i64], |r| {
                Ok(Ack {
                    seq: r.get(0)?,
                    item_id: r.get(1)?,
                    fire_at: r.get(2)?,
                    offset_min: r.get(3)?,
                    action: r.get(4)?,
                    snooze_until: r.get(5)?,
                    acted_at: r.get(6)?,
                })
            })?
            .collect();
        rows
    }

    pub fn delete_acks_up_to(&self, seq: i64) -> Result<()> {
        self.db().execute("delete from acks where seq <= ?1", [seq])?;
        Ok(())
    }

    pub fn clear_acks(&self) -> Result<()> {
        self.db().execute("delete from acks", [])?;
        Ok(())
    }

    // --------------------------------------------------------- ключ — значение

    pub fn kv_get(&self, key: &str) -> Result<Option<String>> {
        self.db().query_row("select value from kv where key = ?1", [key], |r| r.get(0)).optional()
    }

    pub fn kv_set(&self, key: &str, value: &str) -> Result<()> {
        self.db().execute(
            "insert into kv (key, value) values (?1, ?2) on conflict (key) do update set value = excluded.value",
            params![key, value],
        )?;
        Ok(())
    }

    pub fn kv_del(&self, key: &str) -> Result<()> {
        self.db().execute("delete from kv where key = ?1", [key])?;
        Ok(())
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn item(id: &str, updated_at: i64) -> ItemRow {
        ItemRow {
            item: Item {
                id: id.into(),
                title: "Купить хлеб".into(),
                body: "чёрный".into(),
                deadline_at: Some(1_000),
                status: Status::Planned,
                priority: Priority::High,
                reminders: vec![60, 0],
                created_at: 1,
                updated_at,
                completed_at: None,
                deleted_at: None,
                snooze_at: None,
            },
            rev: 0,
            dirty: true,
        }
    }

    #[test]
    fn items_round_trip_and_sync_marks() {
        let s = Store::in_memory().unwrap();
        s.upsert(&item("a", 10)).unwrap();
        assert_eq!(s.get("a").unwrap().unwrap(), item("a", 10));
        assert_eq!(s.dirty_count().unwrap(), 1);
        // Пока ответ сервера шёл, запись поменяли — она остаётся неотправленной.
        assert!(!s.mark_synced("a", 3, 9).unwrap());
        assert!(s.mark_synced("a", 3, 10).unwrap());
        let row = s.get("a").unwrap().unwrap();
        assert_eq!((row.rev, row.dirty), (3, false));
        s.mark_all_for_upload().unwrap();
        let row = s.get("a").unwrap().unwrap();
        assert_eq!((row.rev, row.dirty), (0, true));
    }

    #[test]
    fn sync_tables() {
        let s = Store::in_memory().unwrap();
        s.put_base("a", "{}").unwrap();
        assert_eq!(s.base("a").unwrap().as_deref(), Some("{}"));
        s.put_conflict(&Conflict { id: "a".into(), server_json: None, detail: Some("x".into()), at: 5 }).unwrap();
        assert_eq!(s.conflict_ids().unwrap(), vec!["a".to_string()]);
        s.put_deletion(&Deletion { id: "b".into(), base_rev: 4, at: 1 }).unwrap();
        assert_eq!(s.deletion_count().unwrap(), 1);
        for action in ["done", "snooze"] {
            s.add_ack(&Ack {
                seq: 0,
                item_id: "a".into(),
                fire_at: 1,
                offset_min: 0,
                action: action.into(),
                snooze_until: None,
                acted_at: 2,
            })
            .unwrap();
        }
        let acks = s.acks(10).unwrap();
        assert_eq!(acks.len(), 2);
        s.delete_acks_up_to(acks[0].seq).unwrap();
        assert_eq!(s.acks(10).unwrap().len(), 1);
        s.kv_set("k", "v").unwrap();
        s.kv_set("k", "w").unwrap();
        assert_eq!(s.kv_get("k").unwrap().as_deref(), Some("w"));
    }
}
