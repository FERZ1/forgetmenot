//! Записи на компьютере — повтор ItemsRepository телефона.
//!
//! Правка человека помечает запись «изменено здесь» — синхронизация отправит
//! её на сервер. Повтор звонка после «отложить» живёт только на этом
//! устройстве и такой отметки не ставит. Обо всём, что поменялось, узнают
//! подписчики: экран, будильники и синхронизация.

use std::sync::Arc;

use tokio::sync::broadcast;
use uuid::Uuid;

use crate::model::{take_chars, Item, ItemRow, Priority, Status, MAX_BODY, MAX_TITLE};
use crate::reminders;
use crate::store::{Deletion, Result, Store};
use crate::time::{self, DAY, HOUR};
use crate::CoreEvent;

/// Корзина хранит 30 дней. Сервер чистит свою так же.
pub const TRASH_KEEP: i64 = 30 * DAY;

pub struct Repo {
    store: Arc<Store>,
    events: broadcast::Sender<CoreEvent>,
}

impl Repo {
    pub fn new(store: Arc<Store>, events: broadcast::Sender<CoreEvent>) -> Repo {
        Repo { store, events }
    }

    fn changed(&self, ids: Vec<String>, local: bool) {
        let _ = self.events.send(CoreEvent::Items { ids, local });
    }

    pub fn items(&self) -> Result<Vec<Item>> {
        Ok(self.store.all()?.into_iter().map(|r| r.item).collect())
    }

    pub fn get(&self, id: &str) -> Result<Option<Item>> {
        Ok(self.store.get(id)?.map(|r| r.item))
    }

    /// Запись как она лежит в базе: с ревизией сервера и отметкой «изменено здесь».
    pub fn raw(&self, id: &str) -> Result<Option<ItemRow>> {
        self.store.get(id)
    }

    pub fn schedulable(&self) -> Result<Vec<Item>> {
        self.store.schedulable()
    }

    pub fn unsent_count(&self) -> Result<i64> {
        Ok(self.store.dirty_count()? + self.store.deletion_count()?)
    }

    pub fn create(
        &self,
        title: &str,
        body: &str,
        deadline_at: Option<i64>,
        priority: Priority,
        offsets: &[i32],
        now: i64,
    ) -> Result<Item> {
        let item = Item {
            id: Uuid::new_v4().to_string(),
            title: take_chars(title.trim(), MAX_TITLE),
            body: take_chars(body, MAX_BODY),
            deadline_at,
            status: Status::Planned,
            priority,
            // Без срока напоминаний не бывает — так же проверяет и сервер.
            reminders: if deadline_at.is_none() { Vec::new() } else { reminders::clean(offsets) },
            created_at: now,
            updated_at: now,
            completed_at: None,
            deleted_at: None,
            snooze_at: None,
        };
        self.save(&item, true)?;
        self.changed(vec![item.id.clone()], true);
        Ok(item)
    }

    /// Записать задачу целиком: правка в редакторе и «Отменить».
    pub fn put(&self, item: &Item) -> Result<()> {
        let mut clean = item.clone();
        clean.title = take_chars(clean.title.trim(), MAX_TITLE);
        clean.body = take_chars(&clean.body, MAX_BODY);
        clean.reminders = if clean.deadline_at.is_none() { Vec::new() } else { reminders::clean(&clean.reminders) };
        self.save(&clean, true)?;
        self.changed(vec![clean.id.clone()], true);
        Ok(())
    }

    /// Изменить задачу по действию человека. Возвращает «было — стало».
    fn modify(&self, id: &str, f: impl FnOnce(&Item) -> Item) -> Result<Option<(Item, Item)>> {
        let Some(before) = self.get(id)? else { return Ok(None) };
        let after = f(&before);
        self.save(&after, true)?;
        self.changed(vec![id.to_string()], true);
        Ok(Some((before, after)))
    }

    pub fn mark_done(&self, id: &str, now: i64) -> Result<Option<(Item, Item)>> {
        self.modify(id, |i| Item { status: Status::Done, completed_at: Some(now), snooze_at: None, updated_at: now, ..i.clone() })
    }

    pub fn set_status(&self, id: &str, status: Status, now: i64) -> Result<Option<(Item, Item)>> {
        self.modify(id, |i| Item {
            status,
            completed_at: if status == Status::Done { Some(now) } else { None },
            snooze_at: if status.is_open() { i.snooze_at } else { None },
            updated_at: now,
            ..i.clone()
        })
    }

    pub fn reschedule(&self, id: &str, deadline_at: i64, now: i64) -> Result<Option<(Item, Item)>> {
        self.modify(id, |i| Item { deadline_at: Some(deadline_at), snooze_at: None, updated_at: now, ..i.clone() })
    }

    /// «Отложить» в списке: на день позже, но не раньше завтра, время суток то же.
    pub fn postpone_by_day(&self, id: &str, now: i64) -> Result<Option<i64>> {
        let Some(item) = self.get(id)? else { return Ok(None) };
        let Some(deadline) = item.deadline_at else { return Ok(None) };
        let next = postpone_by_day(deadline, now);
        self.reschedule(id, next, now)?;
        Ok(Some(next))
    }

    /// На N часов от срока, а у просроченной — от текущего момента.
    pub fn postpone_by_hours(&self, id: &str, hours: i64, now: i64) -> Result<Option<i64>> {
        let Some(item) = self.get(id)? else { return Ok(None) };
        let Some(deadline) = item.deadline_at else { return Ok(None) };
        let next = deadline.max(now) + hours * HOUR;
        self.reschedule(id, next, now)?;
        Ok(Some(next))
    }

    pub fn trash(&self, id: &str, now: i64) -> Result<Option<(Item, Item)>> {
        self.modify(id, |i| Item { deleted_at: Some(now), snooze_at: None, updated_at: now, ..i.clone() })
    }

    pub fn restore(&self, id: &str, now: i64) -> Result<Option<(Item, Item)>> {
        self.modify(id, |i| Item { deleted_at: None, updated_at: now, ..i.clone() })
    }

    /// Удалить навсегда. Если сервер эту запись уже видел, удаление уйдёт и туда.
    pub fn delete_forever(&self, id: &str, now: i64) -> Result<()> {
        let existing = self.store.get(id)?;
        self.store.delete(id)?;
        if let Some(row) = existing {
            if row.rev > 0 {
                self.store.put_deletion(&Deletion { id: id.to_string(), base_rev: row.rev, at: now })?;
            }
        }
        self.store.delete_base(id)?;
        self.store.delete_conflict(id)?;
        self.changed(vec![id.to_string()], true);
        Ok(())
    }

    pub fn empty_trash(&self, now: i64) -> Result<usize> {
        let ids = self.store.trash_ids()?;
        for id in &ids {
            self.delete_forever(id, now)?;
        }
        Ok(ids.len())
    }

    /// Корзина хранит 30 дней. Сервер чистит свою так же, поэтому на него это не отправляется.
    pub fn purge_trash(&self, now: i64) -> Result<usize> {
        let n = self.store.purge_trash(now - TRASH_KEEP)?;
        if n > 0 {
            self.changed(Vec::new(), false);
        }
        Ok(n)
    }

    /// «Отложить 10/30/60 минут» на звонке: срок не меняется, появляется повтор.
    pub fn snooze(&self, id: &str, until: i64) -> Result<Option<Item>> {
        let Some(item) = self.get(id)? else { return Ok(None) };
        if !item.is_open() {
            return Ok(None);
        }
        let next = Item { snooze_at: Some(until), ..item };
        self.save(&next, false)?;
        self.changed(vec![id.to_string()], false);
        Ok(Some(next))
    }

    /// Повтор прозвенел — отметка больше не нужна.
    pub fn clear_snooze(&self, id: &str) -> Result<()> {
        if let Some(item) = self.get(id)? {
            if item.snooze_at.is_some() {
                self.save(&Item { snooze_at: None, ..item }, false)?;
                self.changed(vec![id.to_string()], false);
            }
        }
        Ok(())
    }

    // ------------------------------------------------------------ для синхронизации

    pub fn unsent(&self, limit: usize) -> Result<Vec<ItemRow>> {
        self.store.dirty(limit)
    }

    /// Сервер принял правку с ревизией `rev`. false — запись успели поменять ещё раз.
    pub fn mark_synced(&self, id: &str, rev: i64, updated_at: i64) -> Result<bool> {
        let updated = self.store.mark_synced(id, rev, updated_at)?;
        if !updated {
            self.store.set_rev(id, rev)?;
        }
        Ok(updated)
    }

    pub fn set_rev(&self, id: &str, rev: i64) -> Result<()> {
        self.store.set_rev(id, rev)
    }

    /// Версия с сервера: записывается как отправленная.
    pub fn apply_from_server(&self, item: &Item, rev: i64) -> Result<()> {
        self.store.upsert(&ItemRow { item: item.clone(), rev, dirty: false })?;
        self.changed(vec![item.id.clone()], false);
        Ok(())
    }

    /// Запись удалили навсегда на другом устройстве.
    pub fn delete_from_server(&self, id: &str) -> Result<()> {
        self.store.delete(id)?;
        self.changed(vec![id.to_string()], false);
        Ok(())
    }

    pub fn mark_all_for_upload(&self) -> Result<()> {
        self.store.mark_all_for_upload()
    }

    /// Такой id на сервере уже занят записью другой учётной записи (вход под
    /// другим логином). Запись получает новый id и уходит на сервер как новая.
    pub fn rekey(&self, id: &str) -> Result<Option<String>> {
        let Some(old) = self.store.get(id)? else { return Ok(None) };
        let fresh_id = Uuid::new_v4().to_string();
        let fresh = ItemRow { item: Item { id: fresh_id.clone(), ..old.item }, rev: 0, dirty: true };
        self.store.upsert(&fresh)?;
        self.store.delete(id)?;
        self.changed(vec![id.to_string(), fresh_id.clone()], false);
        Ok(Some(fresh_id))
    }

    fn save(&self, item: &Item, mark_dirty: bool) -> Result<()> {
        let existing = self.store.get(&item.id)?;
        let dirty = mark_dirty || existing.as_ref().is_none_or(|r| r.dirty);
        let rev = existing.map_or(0, |r| r.rev);
        self.store.upsert(&ItemRow { item: item.clone(), rev, dirty })
    }
}

/// «Отложить» смахиванием на телефоне и кнопкой здесь: на день позже, но не
/// раньше завтрашнего дня, время суток сохраняется.
pub fn postpone_by_day(deadline: i64, now: i64) -> i64 {
    let local = time::local(deadline);
    let today = time::local_date(now);
    let base = if local.date_naive() > today { local.date_naive() } else { today };
    let next = base.succ_opt().unwrap_or(base);
    time::at_local(next, local.time())
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::time::parse_iso;

    fn repo() -> (Repo, broadcast::Receiver<CoreEvent>) {
        let (tx, rx) = broadcast::channel(64);
        (Repo::new(Arc::new(Store::in_memory().unwrap()), tx), rx)
    }

    #[test]
    fn create_trims_and_cleans() {
        let (r, mut rx) = repo();
        let item = r.create("  Купить хлеб  ", "", None, Priority::Normal, &[60], 1).unwrap();
        assert_eq!(item.title, "Купить хлеб");
        assert!(item.reminders.is_empty());
        assert!(matches!(rx.try_recv(), Ok(CoreEvent::Items { local: true, .. })));
        assert_eq!(r.unsent_count().unwrap(), 1);
    }

    #[test]
    fn snooze_does_not_mark_dirty() {
        let (r, _rx) = repo();
        let item = r.create("Позвонить", "", Some(10_000_000), Priority::Normal, &[0], 1).unwrap();
        r.mark_synced(&item.id, 1, item.updated_at).unwrap();
        r.snooze(&item.id, 5_000).unwrap();
        let row = r.raw(&item.id).unwrap().unwrap();
        assert_eq!((row.dirty, row.item.snooze_at), (false, Some(5_000)));
        r.mark_done(&item.id, 2).unwrap();
        let row = r.raw(&item.id).unwrap().unwrap();
        assert!(row.dirty && row.item.snooze_at.is_none() && row.item.status == Status::Done);
    }

    #[test]
    fn delete_forever_records_deletion_only_for_synced() {
        let (r, _rx) = repo();
        let local_only = r.create("a", "", None, Priority::Normal, &[], 1).unwrap();
        let synced = r.create("b", "", None, Priority::Normal, &[], 1).unwrap();
        r.mark_synced(&synced.id, 4, synced.updated_at).unwrap();
        r.delete_forever(&local_only.id, 2).unwrap();
        r.delete_forever(&synced.id, 2).unwrap();
        assert_eq!(r.store.deletion_ids().unwrap(), vec![synced.id.clone()]);
        assert!(r.items().unwrap().is_empty());
    }

    #[test]
    fn postpone_rules() {
        let now = parse_iso("2026-12-17T11:00:00Z").unwrap(); // 14:00 Москвы
        // Сегодня 18:00 → завтра 18:00.
        let today_evening = parse_iso("2026-12-17T15:00:00Z").unwrap();
        assert_eq!(postpone_by_day(today_evening, now), parse_iso("2026-12-18T15:00:00Z").unwrap());
        // Вчерашняя просроченная → завтра, а не сегодня в прошлом.
        let yesterday = parse_iso("2026-12-16T07:00:00Z").unwrap();
        assert_eq!(postpone_by_day(yesterday, now), parse_iso("2026-12-18T07:00:00Z").unwrap());
        // Послезавтрашняя → на день позже её дня.
        let later = parse_iso("2026-12-19T07:00:00Z").unwrap();
        assert_eq!(postpone_by_day(later, now), parse_iso("2026-12-20T07:00:00Z").unwrap());
    }

    #[test]
    fn rekey_moves_item_to_new_id() {
        let (r, _rx) = repo();
        let item = r.create("a", "", None, Priority::Normal, &[], 1).unwrap();
        r.mark_synced(&item.id, 3, item.updated_at).unwrap();
        let fresh = r.rekey(&item.id).unwrap().unwrap();
        assert!(r.get(&item.id).unwrap().is_none());
        let row = r.raw(&fresh).unwrap().unwrap();
        assert_eq!((row.rev, row.dirty, row.item.title.as_str()), (0, true, "a"));
    }
}
