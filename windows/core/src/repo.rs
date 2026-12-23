//! Записи на компьютере — повтор ItemsRepository телефона.
//!
//! Правка человека помечает запись «изменено здесь» — синхронизация отправит
//! её на сервер. Повтор звонка после «отложить» живёт только на этом
//! устройстве и такой отметки не ставит. Обо всём, что поменялось, узнают
//! подписчики: экран, будильники и синхронизация.

use std::collections::HashSet;
use std::path::Path;
use std::sync::Arc;

use tokio::sync::broadcast;
use uuid::Uuid;

use crate::files::{self, FileError, Files};
use crate::model::{
    clean_color, clean_line, take_chars, AiRequest, AiResult, Alert, Attachment, Category, ChecklistEntry, Content,
    Item, ItemRow, Money, Priority, Status, AI_PROVIDERS, MAX_AI_PROMPT, MAX_ATTACHMENTS, MAX_BODY, MAX_CATEGORY_NAME,
    MAX_CHECKLIST, MAX_CHECKLIST_TEXT, MAX_TITLE,
};
use crate::reminders;
use crate::repeat;
use crate::store::{CategoryRow, Deletion, FileState, Result, Store};
use crate::time::{self, now_ms, DAY, HOUR};
use crate::CoreEvent;

/// Почему не получилось с категорией.
#[derive(Debug, thiserror::Error)]
pub enum CategoryError {
    #[error("категория с таким именем уже есть")]
    NameTaken,
    #[error("пустое имя")]
    EmptyName,
    #[error("база: {0}")]
    Store(#[from] rusqlite::Error),
}

/// Почему не получилось с вложением.
#[derive(Debug, thiserror::Error)]
pub enum AttachError {
    #[error("записи нет")]
    NoItem,
    #[error("у записи уже 20 вложений")]
    TooMany,
    #[error(transparent)]
    File(#[from] FileError),
    #[error("база: {0}")]
    Store(#[from] rusqlite::Error),
}

/// Корзина хранит 30 дней. Сервер чистит свою так же.
pub const TRASH_KEEP: i64 = 30 * DAY;

pub struct Repo {
    store: Arc<Store>,
    events: broadcast::Sender<CoreEvent>,
    files: Arc<Files>,
}

impl Repo {
    pub fn new(store: Arc<Store>, events: broadcast::Sender<CoreEvent>, files: Arc<Files>) -> Repo {
        Repo { store, events, files }
    }

    pub fn files(&self) -> &Arc<Files> {
        &self.files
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

    #[allow(clippy::too_many_arguments)]
    pub fn create(
        &self,
        title: &str,
        body: &str,
        deadline_at: Option<i64>,
        priority: Priority,
        offsets: &[i32],
        content: &Content,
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
            // Вложения добавляются к уже созданной записи: файлу нужна запись, к которой он едет.
            // Запрос к ИИ — новый (свой id и время); ответ пишет только сервер.
            content: Content {
                attachments: Vec::new(),
                ai: new_request(None, content.ai.as_ref(), now),
                ai_result: None,
                ..content.cleaned()
            },
        };
        let item = fit_repeat(item);
        self.save(&item, true)?;
        self.changed(vec![item.id.clone()], true);
        Ok(item)
    }

    /// Записать задачу целиком: правка в редакторе и «Отменить».
    pub fn put(&self, item: &Item) -> Result<()> {
        let wanted = item.content.ai.clone();
        let mut clean = item.clone();
        clean.title = take_chars(clean.title.trim(), MAX_TITLE);
        clean.body = take_chars(&clean.body, MAX_BODY);
        clean.reminders = if clean.deadline_at.is_none() { Vec::new() } else { reminders::clean(&clean.reminders) };
        clean.content = clean.content.cleaned();
        // Вложения меняются только своими командами: экран не знает, какие файлы лежат здесь.
        // Ответ ИИ пишет только сервер; запрос — новый, только если поменяли текст или модель.
        if let Some(existing) = self.get(&clean.id)? {
            clean.content.attachments = existing.content.attachments;
            clean.content.ai = new_request(existing.content.ai.as_ref(), wanted.as_ref(), now_ms());
            clean.content.ai_result = existing.content.ai_result;
        } else {
            clean.content.attachments.clear();
            clean.content.ai = new_request(None, wanted.as_ref(), now_ms());
            clean.content.ai_result = None;
        }
        let clean = fit_repeat(clean);
        self.save(&clean, true)?;
        self.changed(vec![clean.id.clone()], true);
        Ok(())
    }

    // --------------------------------------------------------------------- ИИ

    /// «Спросить ещё раз»: тот же запрос с новым id — сервер поставит его в очередь заново.
    pub fn ai_ask_again(&self, id: &str, now: i64) -> Result<Option<(Item, Item)>> {
        let Some(item) = self.get(id)? else { return Ok(None) };
        let Some(current) = item.content.ai.clone() else { return Ok(None) };
        self.modify(id, |i| {
            let mut next = i.clone();
            next.content.ai = Some(AiRequest { id: Uuid::new_v4().to_string(), at: now, ..current });
            next.updated_at = now.max(i.updated_at + 1);
            next
        })
    }

    /// Ответ ИИ от сервера — без правки самой записи: это поле пишет только сервер,
    /// и оно не ждёт отправки неотправленных правок.
    pub fn set_ai_result(&self, id: &str, result: Option<&AiResult>) -> Result<()> {
        let Some(mut row) = self.store.get(id)? else { return Ok(()) };
        if row.item.content.ai_result.as_ref() == result {
            return Ok(());
        }
        row.item.content.ai_result = result.cloned();
        self.store.upsert(&row)?;
        self.changed(vec![id.to_string()], false);
        Ok(())
    }

    // ----------------------------------------------------------------- чек-лист

    fn modify_content(&self, id: &str, f: impl FnOnce(&mut Content)) -> Result<Option<(Item, Item)>> {
        self.modify(id, |i| {
            let mut next = i.clone();
            f(&mut next.content);
            next.content = next.content.cleaned();
            next.updated_at = now_ms().max(i.updated_at + 1);
            next
        })
    }

    pub fn check_add(&self, id: &str, text: &str) -> Result<Option<ChecklistEntry>> {
        let text = clean_line(text, MAX_CHECKLIST_TEXT);
        if text.is_empty() {
            return Ok(None);
        }
        let entry = ChecklistEntry { id: Uuid::new_v4().to_string(), text, done: false, position: i32::MAX };
        let Some(item) = self.get(id)? else { return Ok(None) };
        if item.content.checklist.len() >= MAX_CHECKLIST {
            return Ok(None);
        }
        let added = entry.clone();
        self.modify_content(id, |c| c.checklist.push(entry))?;
        Ok(Some(added))
    }

    pub fn check_set(&self, id: &str, entry_id: &str, text: Option<&str>, done: Option<bool>) -> Result<()> {
        self.modify_content(id, |c| {
            for e in c.checklist.iter_mut().filter(|e| e.id == entry_id) {
                if let Some(text) = text {
                    let text = clean_line(text, MAX_CHECKLIST_TEXT);
                    if !text.is_empty() {
                        e.text = text;
                    }
                }
                if let Some(done) = done {
                    e.done = done;
                }
            }
        })?;
        Ok(())
    }

    pub fn check_remove(&self, id: &str, entry_id: &str) -> Result<()> {
        self.modify_content(id, |c| c.checklist.retain(|e| e.id != entry_id))?;
        Ok(())
    }

    /// Переставить пункт на место `index` (считая с нуля).
    pub fn check_move(&self, id: &str, entry_id: &str, index: usize) -> Result<()> {
        self.modify_content(id, |c| {
            let Some(from) = c.checklist.iter().position(|e| e.id == entry_id) else { return };
            let entry = c.checklist.remove(from);
            let to = index.min(c.checklist.len());
            c.checklist.insert(to, entry);
            for (position, e) in c.checklist.iter_mut().enumerate() {
                e.position = position as i32;
            }
        })?;
        Ok(())
    }

    // ---------------------------------------------------------------- категории

    pub fn categories(&self) -> Result<Vec<Category>> {
        Ok(self.store.categories()?.into_iter().map(|r| r.category).collect())
    }

    fn name_taken(&self, name: &str, except: Option<&str>) -> Result<bool> {
        let lower = name.to_lowercase();
        Ok(self.store.categories()?.iter().any(|r| Some(r.category.id.as_str()) != except && r.category.name.to_lowercase() == lower))
    }

    pub fn create_category(&self, name: &str, color: &str) -> std::result::Result<Category, CategoryError> {
        let name = clean_line(name, MAX_CATEGORY_NAME);
        if name.is_empty() {
            return Err(CategoryError::EmptyName);
        }
        if self.name_taken(&name, None)? {
            return Err(CategoryError::NameTaken);
        }
        let position = self.store.categories()?.iter().map(|r| r.category.position + 1).max().unwrap_or(0);
        let category = Category { id: Uuid::new_v4().to_string(), name, color: clean_color(color), position };
        self.store.put_category(&CategoryRow { category: category.clone(), dirty: true, known: false })?;
        self.changed(Vec::new(), true);
        Ok(category)
    }

    pub fn update_category(&self, category: &Category) -> std::result::Result<(), CategoryError> {
        let Some(row) = self.store.category(&category.id)? else { return Ok(()) };
        let name = clean_line(&category.name, MAX_CATEGORY_NAME);
        if name.is_empty() {
            return Err(CategoryError::EmptyName);
        }
        if self.name_taken(&name, Some(&category.id))? {
            return Err(CategoryError::NameTaken);
        }
        let next = Category { name, color: clean_color(&category.color), ..category.clone() };
        self.store.put_category(&CategoryRow { category: next, dirty: true, known: row.known })?;
        self.changed(Vec::new(), true);
        Ok(())
    }

    /// Порядок категорий: id по порядку.
    pub fn reorder_categories(&self, ids: &[String]) -> Result<()> {
        for (position, id) in ids.iter().enumerate() {
            if let Some(row) = self.store.category(id)? {
                if row.category.position != position as i32 {
                    let category = Category { position: position as i32, ..row.category };
                    self.store.put_category(&CategoryRow { category, dirty: true, known: row.known })?;
                }
            }
        }
        self.changed(Vec::new(), true);
        Ok(())
    }

    /// Удалить категорию. Записи остаются — только без неё. Записи не помечаются
    /// изменёнными: сервер, получив удаление, сам уберёт категорию у своих записей.
    pub fn delete_category(&self, id: &str) -> Result<()> {
        let Some(row) = self.store.category(id)? else { return Ok(()) };
        self.store.delete_category(id)?;
        if row.known {
            self.store.put_category_deletion(id, now_ms())?;
        }
        let touched = self.store.replace_category_in_items(id, None)?;
        self.changed(touched, true);
        Ok(())
    }

    // ----------------------------------------------------------------- вложения

    /// Добавить файл к записи: копия ложится в папку вложений, описание — в запись.
    pub fn attach(&self, id: &str, source: &Path) -> std::result::Result<Attachment, AttachError> {
        let Some(item) = self.get(id)? else { return Err(AttachError::NoItem) };
        if item.content.attachments.len() >= MAX_ATTACHMENTS {
            return Err(AttachError::TooMany);
        }
        let attachment_id = Uuid::new_v4().to_string();
        let imported = self.files.import(&attachment_id, source)?;
        let name = files::clean_file_name(&source.file_name().map(|n| n.to_string_lossy().to_string()).unwrap_or_default());
        let attachment = Attachment {
            id: attachment_id.clone(),
            mime: files::mime_for(&name).to_string(),
            name,
            size: imported.size,
            sha256: imported.sha256,
            created_at: now_ms(),
            uploaded: false,
        };
        self.store.put_file(&attachment_id, id, FileState::Upload)?;
        let added = attachment.clone();
        self.modify_content(id, |c| c.attachments.push(attachment))?;
        Ok(added)
    }

    pub fn detach(&self, id: &str, attachment_id: &str) -> Result<()> {
        self.modify_content(id, |c| c.attachments.retain(|a| a.id != attachment_id))?;
        self.files.remove(attachment_id);
        self.store.delete_file(attachment_id)?;
        Ok(())
    }

    /// Копия файла здесь есть — путь к ней.
    pub fn local_file(&self, attachment_id: &str) -> Option<std::path::PathBuf> {
        self.files.path(attachment_id).filter(|p| p.is_file())
    }

    /// Убрать файлы, на которые больше не ссылается ни одна запись.
    pub fn cleanup_files(&self) -> Result<usize> {
        let mut keep: HashSet<String> = HashSet::new();
        for row in self.store.all()? {
            keep.extend(row.item.content.attachments.iter().map(|a| a.id.clone()));
        }
        for (attachment_id, _) in self.store.files()? {
            if !keep.contains(&attachment_id) {
                self.store.delete_file(&attachment_id)?;
            }
        }
        Ok(self.files.retain(&keep))
    }

    fn forget_files(&self, item: &Item, keep: &HashSet<String>) -> Result<()> {
        for attachment in &item.content.attachments {
            if !keep.contains(&attachment.id) {
                self.files.remove(&attachment.id);
                self.store.delete_file(&attachment.id)?;
            }
        }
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

    /// «Готово». Повторяющаяся задача не закрывается: срок переезжает на
    /// следующий раз, в историю ложится «сделано», чек-лист сбрасывается.
    pub fn mark_done(&self, id: &str, now: i64) -> Result<Option<(Item, Item)>> {
        Ok(self.complete(id, now)?.map(|c| (c.before, c.after)))
    }

    /// «Готово» («Оплачено» у записи с суммой). У повторяющегося платежа ещё и
    /// записывается трата — отдельная выполненная запись с той же суммой и ссылкой
    /// на платёж; разовый платёж, закрываясь, сам становится тратой. Так же делает
    /// сервер на кнопку в Telegram (server/fmn/item_actions.py).
    pub fn complete(&self, id: &str, now: i64) -> Result<Option<Completed>> {
        let Some(before) = self.get(id)? else { return Ok(None) };
        let after = match repeating(&before) {
            Some((rule, deadline)) => advanced(&before, repeat::after_done(rule, deadline, now), true, now),
            None => Item { status: Status::Done, completed_at: Some(now), snooze_at: None, updated_at: now, ..before.clone() },
        };
        self.save(&after, true)?;
        let mut ids = vec![id.to_string()];
        let expense = match (repeating(&before), &before.content.money) {
            (Some(_), Some(money)) => {
                let paid = expense_of(&before, money, now);
                self.save(&paid, true)?;
                ids.push(paid.id.clone());
                Some(paid.id)
            }
            _ => None,
        };
        self.changed(ids, true);
        Ok(Some(Completed { before, after, expense }))
    }

    /// «Отменить» после «Готово»: запись — как была, записанная трата — удаляется.
    pub fn undo_complete(&self, before: &Item, expense: Option<&str>, now: i64) -> Result<()> {
        self.put(before)?;
        if let Some(expense) = expense {
            self.delete_forever(expense, now)?;
        }
        Ok(())
    }

    /// Трата — уже потраченное (этап 6): выполненная запись с суммой на этот день.
    pub fn record_expense(&self, title: &str, money: &Money, spent_at: i64, category_ids: &[String], now: i64) -> Result<Item> {
        let item = Item {
            id: Uuid::new_v4().to_string(),
            title: clean_line(title, MAX_TITLE),
            body: String::new(),
            deadline_at: None,
            status: Status::Done,
            priority: Priority::Normal,
            reminders: Vec::new(),
            created_at: now,
            updated_at: now,
            completed_at: Some(spent_at),
            deleted_at: None,
            snooze_at: None,
            content: Content {
                category_ids: category_ids.to_vec(),
                money: Some(Money { of: None, ..money.clone() }),
                ..Content::default()
            }
            .cleaned(),
        };
        if item.title.is_empty() || item.content.money.is_none() {
            return Err(rusqlite::Error::InvalidParameterName("трата без названия или суммы".into()));
        }
        self.save(&item, true)?;
        self.changed(vec![item.id.clone()], true);
        Ok(item)
    }

    pub fn set_status(&self, id: &str, status: Status, now: i64) -> Result<Option<(Item, Item)>> {
        if status == Status::Done {
            return self.mark_done(id, now);
        }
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

    /// Невыполненные разы повторяющихся задач, которым пора смениться следующими:
    /// срок переезжает, в историю ложится «пропущено». Зовётся расписанием звонков.
    pub fn advance_repeats(&self, now: i64) -> Result<Vec<String>> {
        let mut ids = Vec::new();
        for item in self.store.schedulable()? {
            let Some((rule, deadline)) = repeating(&item) else { continue };
            if let Some(next) = repeat::catch_up(rule, deadline, &item.reminders, now) {
                self.save(&advanced(&item, next, false, now), true)?;
                ids.push(item.id.clone());
            }
        }
        if !ids.is_empty() {
            self.changed(ids.clone(), true);
        }
        Ok(ids)
    }

    /// Будущие разы повторяющихся задач с `from` по `to` — для календаря:
    /// ближайший раз — это сам срок записи, здесь только следующие за ним.
    pub fn repeat_occurrences(&self, from: i64, to: i64) -> Result<Vec<(String, i64)>> {
        let mut out = Vec::new();
        for item in self.store.schedulable()? {
            let Some((rule, deadline)) = repeating(&item) else { continue };
            for at in rule.occurrences(deadline, to, 400) {
                if at >= from {
                    out.push((item.id.clone(), at));
                }
            }
        }
        Ok(out)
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

    /// Закрепить запись наверху списков или открепить (0.10.0) — на всех устройствах.
    pub fn set_pinned(&self, id: &str, pinned: bool, now: i64) -> Result<Option<(Item, Item)>> {
        self.modify(id, |i| {
            let mut next = i.clone();
            next.content.pinned = pinned;
            next.updated_at = now;
            next
        })
    }

    pub fn restore(&self, id: &str, now: i64) -> Result<Option<(Item, Item)>> {
        self.modify(id, |i| Item { deleted_at: None, updated_at: now, ..i.clone() })
    }

    /// Удалить навсегда. Если сервер эту запись уже видел, удаление уйдёт и туда.
    pub fn delete_forever(&self, id: &str, now: i64) -> Result<()> {
        let existing = self.store.get(id)?;
        self.store.delete(id)?;
        if let Some(row) = existing {
            self.forget_files(&row.item, &HashSet::new())?;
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
            self.cleanup_files()?;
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

    /// Версия с сервера: записывается как отправленная. Файлы вложений, которых
    /// в ней больше нет, — убираются и отсюда.
    pub fn apply_from_server(&self, item: &Item, rev: i64) -> Result<()> {
        if let Some(old) = self.store.get(&item.id)? {
            let keep: HashSet<String> = item.content.attachments.iter().map(|a| a.id.clone()).collect();
            self.forget_files(&old.item, &keep)?;
        }
        self.store.upsert(&ItemRow { item: item.clone(), rev, dirty: false })?;
        self.changed(vec![item.id.clone()], false);
        Ok(())
    }

    /// Переход на этап 4: содержимое, которое сервер уже знал (из базы), а прежняя
    /// версия программы не хранила, — объединить со своим (своё могли добавить уже
    /// после обновления). Запись не помечается изменённой: это и так версия сервера.
    pub fn merge_content_from_server(&self, id: &str, server: &Content) -> Result<bool> {
        let Some(mut row) = self.store.get(id)? else { return Ok(false) };
        let local = row.item.content.clone();
        let mut category_ids = server.category_ids.clone();
        for c in &local.category_ids {
            if !category_ids.contains(c) {
                category_ids.push(c.clone());
            }
        }
        let mut tags = server.tags.clone();
        tags.extend(local.tags.iter().cloned());
        let known: HashSet<&str> = server.checklist.iter().map(|e| e.id.as_str()).collect();
        let mut checklist = server.checklist.clone();
        // Свои пункты — после серверных, в своём порядке.
        checklist.extend(
            local
                .checklist
                .iter()
                .filter(|e| !known.contains(e.id.as_str()))
                .map(|e| ChecklistEntry { position: e.position.saturating_add(LOCAL_AFTER), ..e.clone() }),
        );
        let mut attachments = server.attachments.clone();
        for a in &local.attachments {
            if !attachments.iter().any(|x| x.id == a.id) {
                attachments.push(a.clone());
            }
        }
        let merged = Content {
            category_ids,
            tags,
            checklist,
            attachments,
            // Повтор, заведённый здесь после обновления, — свой; иначе — серверный.
            repeat: local.repeat.clone().or_else(|| server.repeat.clone()),
            history: repeat::union_history(&server.history, &local.history),
            // Так же сумма и способ напоминания (этап 6).
            money: local.money.clone().or_else(|| server.money.clone()),
            alert: if local.alert == Alert::Quiet { Alert::Quiet } else { server.alert },
            // Запрос к ИИ (этап 7) — так же; ответ пишет только сервер.
            // Тот же запрос — каким его знает сервер: версия до 0.8.1 не хранила режим.
            ai: match (&local.ai, &server.ai) {
                (Some(mine), Some(theirs)) if mine.id == theirs.id => Some(theirs.clone()),
                (Some(mine), _) => Some(mine.clone()),
                (None, theirs) => theirs.clone(),
            },
            ai_result: server.ai_result.clone().or_else(|| local.ai_result.clone()),
            // Сервер (этап 8) — свой, если завели уже после обновления; иначе — серверный.
            server: local.server.clone().or_else(|| server.server.clone()),
            // Закрепление (0.10.0): закрепили здесь после обновления или на другом устройстве.
            pinned: local.pinned || server.pinned,
        }
        .cleaned();
        if merged == local {
            return Ok(false);
        }
        row.item.content = merged;
        self.store.upsert(&row)?;
        self.changed(vec![id.to_string()], false);
        Ok(true)
    }

    /// Содержимое записи по версии сервера — без правки самой записи (та же ревизия).
    pub fn set_content_from_server(&self, id: &str, content: &Content) -> Result<()> {
        let Some(mut row) = self.store.get(id)? else { return Ok(()) };
        let keep: HashSet<String> = content.attachments.iter().map(|a| a.id.clone()).collect();
        self.forget_files(&row.item, &keep)?;
        if row.item.content == *content {
            return Ok(());
        }
        row.item.content = content.clone();
        self.store.upsert(&row)?;
        self.changed(vec![id.to_string()], false);
        Ok(())
    }

    /// Запись удалили навсегда на другом устройстве.
    pub fn delete_from_server(&self, id: &str) -> Result<()> {
        if let Some(old) = self.store.get(id)? {
            self.forget_files(&old.item, &HashSet::new())?;
        }
        self.store.delete(id)?;
        self.changed(vec![id.to_string()], false);
        Ok(())
    }

    pub fn mark_all_for_upload(&self) -> Result<()> {
        self.store.mark_all_for_upload()
    }

    /// Пометить запись изменённой без правки содержимого — чтобы она ушла на сервер снова.
    pub fn touch(&self, id: &str) -> Result<()> {
        if let Some(mut row) = self.store.get(id)? {
            row.dirty = true;
            row.item.updated_at = now_ms().max(row.item.updated_at + 1);
            self.store.upsert(&row)?;
        }
        Ok(())
    }

    /// Такой id на сервере уже занят записью другой учётной записи (вход под
    /// другим логином). Запись получает новый id и уходит на сервер как новая.
    pub fn rekey(&self, id: &str) -> Result<Option<String>> {
        let Some(old) = self.store.get(id)? else { return Ok(None) };
        let fresh_id = Uuid::new_v4().to_string();
        let fresh = ItemRow { item: Item { id: fresh_id.clone(), ..old.item }, rev: 0, dirty: true };
        self.store.upsert(&fresh)?;
        self.store.delete(id)?;
        // Файлы вложений едут за записью под новым id.
        for attachment in &fresh.item.content.attachments {
            if let Some(FileState::Upload) = self.store.file_state(&attachment.id)? {
                self.store.put_file(&attachment.id, &fresh_id, FileState::Upload)?;
            }
        }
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

/// Сдвиг мест своих пунктов чек-листа при объединении с серверными: они встают после.
const LOCAL_AFTER: i32 = 1_000_000;

/// Запрос к ИИ после правки: прежний, если текст, модель и режим те же; новый (свой
/// id и время) — если поменяли; никакого — если текст стёрли.
/// Экран присылает только текст, модель и режим — id и время здесь не важны.
fn new_request(before: Option<&AiRequest>, wanted: Option<&AiRequest>, now: i64) -> Option<AiRequest> {
    let wanted = wanted?;
    let prompt = take_chars(wanted.prompt.trim(), MAX_AI_PROMPT);
    if prompt.is_empty() {
        return None;
    }
    let provider = wanted.provider.clone().filter(|p| AI_PROVIDERS.contains(&p.as_str()));
    let mode = crate::model::ai_mode(&wanted.mode);
    match before {
        Some(old) if old.prompt == prompt && old.provider == provider && old.mode == mode => Some(old.clone()),
        _ => Some(AiRequest { prompt, provider, id: Uuid::new_v4().to_string(), at: now, mode }),
    }
}

/// Итог «Готово»: прежняя и новая версия записи и трата, если это был повторяющийся платёж.
#[derive(Clone, Debug)]
pub struct Completed {
    pub before: Item,
    pub after: Item,
    pub expense: Option<String>,
}

/// Трата по платежу: та же сумма, статья, категории и теги, ссылка на платёж.
fn expense_of(payment: &Item, money: &Money, now: i64) -> Item {
    Item {
        id: Uuid::new_v4().to_string(),
        title: payment.title.clone(),
        body: String::new(),
        deadline_at: None,
        status: Status::Done,
        priority: Priority::Normal,
        reminders: Vec::new(),
        created_at: now,
        updated_at: now,
        completed_at: Some(now),
        deleted_at: None,
        snooze_at: None,
        content: Content {
            category_ids: payment.content.category_ids.clone(),
            tags: payment.content.tags.clone(),
            money: Some(Money { of: Some(payment.id.clone()), ..money.clone() }),
            ..Content::default()
        },
    }
}

/// Правило и срок открытой повторяющейся задачи.
fn repeating(item: &Item) -> Option<(&repeat::Repeat, i64)> {
    if !item.is_open() {
        return None;
    }
    Some((item.content.repeat.as_ref()?, item.deadline_at?))
}

/// Следующий раз: срок переезжает, прежний — в историю, чек-лист — заново.
/// В работе, если новый срок сегодня, — как сделал бы сервер в полночь.
fn advanced(item: &Item, next: i64, done: bool, now: i64) -> Item {
    let mut after = item.clone();
    if let Some(deadline) = item.deadline_at {
        after.content.history.push(repeat::HistoryEntry { at: deadline, done, when: now });
    }
    after.deadline_at = Some(next);
    after.status = if time::local_date(next) <= time::local_date(now) { Status::Active } else { Status::Planned };
    after.completed_at = None;
    after.snooze_at = None;
    after.updated_at = now.max(item.updated_at + 1);
    for entry in &mut after.content.checklist {
        entry.done = false;
    }
    after.content = after.content.cleaned();
    after
}

/// Повтор без срока не бывает. Если расписание только что заведено (якорь — сам
/// срок), а день недели срока в него не входит, срок встаёт на первый день по
/// расписанию: «по пн и пт», заведённое в среду, начинается с пятницы.
fn fit_repeat(mut item: Item) -> Item {
    if item.deadline_at.is_none() {
        item.content.repeat = None;
    }
    if let (Some(rule), Some(deadline)) = (&item.content.repeat, item.deadline_at) {
        let weekday = chrono::Datelike::weekday(&time::local_date(deadline)).number_from_monday();
        if rule.anchor == deadline && rule.freq == repeat::Freq::Week && !rule.days.contains(&weekday) {
            item.deadline_at = Some(rule.next_after(deadline));
        }
    }
    item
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
        let dir = std::env::temp_dir().join(format!("fmn-repo-{}-{}", std::process::id(), Uuid::new_v4()));
        (Repo::new(Arc::new(Store::in_memory().unwrap()), tx, Arc::new(Files::new(dir))), rx)
    }

    fn t(s: &str) -> i64 {
        parse_iso(s).unwrap()
    }

    /// «Проверить бэкапы» по понедельникам в 09:00 с чек-листом — 21.12.2026 первый раз.
    fn mondays(r: &Repo) -> Item {
        let monday = t("2026-12-21T06:00:00Z");
        let content = Content {
            checklist: vec![ChecklistEntry { id: "c1".into(), text: "База".into(), done: false, position: 0 }],
            repeat: Some(repeat::Repeat { freq: repeat::Freq::Week, every: 1, days: vec![1], anchor: monday }),
            ..Content::default()
        };
        r.create("Проверить бэкапы", "", Some(monday), Priority::Normal, &[60, 15, 0], &content, t("2026-12-19T10:00:00Z"))
            .unwrap()
    }

    #[test]
    fn done_moves_recurring_task_to_next_time() {
        let (r, _rx) = repo();
        let item = mondays(&r);
        r.check_set(&item.id, "c1", None, Some(true)).unwrap();
        let now = t("2026-12-21T07:30:00Z");
        let (before, after) = r.mark_done(&item.id, now).unwrap().unwrap();
        assert_eq!(after.deadline_at, Some(t("2026-12-28T06:00:00Z")));
        assert_eq!(after.status, Status::Planned);
        assert!(after.completed_at.is_none() && after.is_open());
        assert_eq!(after.content.history, vec![repeat::HistoryEntry { at: t("2026-12-21T06:00:00Z"), done: true, when: now }]);
        assert!(!after.content.checklist[0].done, "чек-лист — заново на новый раз");
        // «Отменить» возвращает прежний раз целиком.
        r.put(&before).unwrap();
        let back = r.get(&item.id).unwrap().unwrap();
        assert_eq!(back.deadline_at, Some(t("2026-12-21T06:00:00Z")));
        assert!(back.content.history.is_empty() && back.content.checklist[0].done);
        // Тот же «Готово» через меню статуса.
        let (_, again) = r.set_status(&item.id, Status::Done, now).unwrap().unwrap();
        assert_eq!(again.deadline_at, Some(t("2026-12-28T06:00:00Z")));
    }

    fn vps() -> Money {
        Money { amount: 59000, currency: "RUB".into(), category: "server".into(), of: None }
    }

    #[test]
    fn paid_recurring_payment_moves_and_records_an_expense() {
        let (r, _rx) = repo();
        let due = t("2026-12-24T07:00:00Z");
        let content = Content {
            category_ids: vec!["cat-vpn".into()],
            money: Some(vps()),
            alert: Alert::Quiet,
            repeat: Some(repeat::Repeat { freq: repeat::Freq::Month, every: 1, days: vec![], anchor: due }),
            ..Content::default()
        };
        let payment = r.create("VPS Timeweb", "", Some(due), Priority::Normal, &[4320, 1440, 0], &content, 1).unwrap();
        let now = t("2026-12-23T09:00:00Z");
        let done = r.complete(&payment.id, now).unwrap().unwrap();
        assert_eq!(done.after.deadline_at, Some(t("2027-01-24T07:00:00Z")));
        let expense = r.get(done.expense.as_deref().unwrap()).unwrap().unwrap();
        assert_eq!(expense.status, Status::Done);
        assert_eq!(expense.completed_at, Some(now));
        assert!(expense.deadline_at.is_none() && expense.reminders.is_empty());
        assert_eq!(expense.content.money, Some(Money { of: Some(payment.id.clone()), ..vps() }));
        assert_eq!(expense.content.category_ids, vec!["cat-vpn".to_string()]);
        assert!(r.raw(&expense.id).unwrap().unwrap().dirty, "трата уходит на сервер");

        // «Отменить»: платёж — как был, трата — исчезла.
        r.undo_complete(&done.before, done.expense.as_deref(), now).unwrap();
        assert_eq!(r.get(&payment.id).unwrap().unwrap().deadline_at, Some(due));
        assert!(r.get(&expense.id).unwrap().is_none());
    }

    fn asking(prompt: &str) -> Content {
        Content {
            ai: Some(AiRequest { prompt: prompt.into(), provider: None, id: "из-экрана".into(), at: 0,
                                 mode: "standard".into() }),
            ..Content::default()
        }
    }

    #[test]
    fn ai_request_gets_its_own_id_and_changes_only_with_the_text() {
        let (r, _rx) = repo();
        let item = r.create("Собрать ПК", "", None, Priority::Normal, &[], &asking("  Подбери БП  "), 10).unwrap();
        let first = item.content.ai.clone().unwrap();
        assert_eq!(first.prompt, "Подбери БП");
        assert_ne!(first.id, "из-экрана", "id запроса даёт ядро, а не экран");
        assert_eq!(first.at, 10);

        // Правка без смены запроса — запрос тот же: сервер не спросит второй раз.
        r.put(&Item { title: "Собрать ПК Петрову".into(), ..r.get(&item.id).unwrap().unwrap() }).unwrap();
        assert_eq!(r.get(&item.id).unwrap().unwrap().content.ai.unwrap().id, first.id);

        // Другой текст или другая модель — новый запрос.
        let mut edited = r.get(&item.id).unwrap().unwrap();
        edited.content.ai.as_mut().unwrap().prompt = "Подбери видеокарту".into();
        r.put(&edited).unwrap();
        let second = r.get(&item.id).unwrap().unwrap().content.ai.unwrap();
        assert_ne!(second.id, first.id);
        let mut other_model = r.get(&item.id).unwrap().unwrap();
        other_model.content.ai.as_mut().unwrap().provider = Some("claude".into());
        r.put(&other_model).unwrap();
        assert_ne!(r.get(&item.id).unwrap().unwrap().content.ai.unwrap().id, second.id);

        // Глубокий анализ — тоже новый запрос (0.8.1); режим не теряется при правке.
        let mut deep = r.get(&item.id).unwrap().unwrap();
        let before_deep = deep.content.ai.clone().unwrap();
        deep.content.ai.as_mut().unwrap().mode = "deep".into();
        r.put(&deep).unwrap();
        let deep_request = r.get(&item.id).unwrap().unwrap().content.ai.unwrap();
        assert_ne!(deep_request.id, before_deep.id);
        assert_eq!(deep_request.mode, "deep");
        r.put(&Item { title: "Собрать ПК Сидорову".into(), ..r.get(&item.id).unwrap().unwrap() }).unwrap();
        assert_eq!(r.get(&item.id).unwrap().unwrap().content.ai.unwrap(), deep_request);

        // «Спросить ещё раз» — тот же текст и режим, новый id.
        let (_, again) = r.ai_ask_again(&item.id, 99).unwrap().unwrap();
        let asked = again.content.ai.unwrap();
        assert_eq!((asked.prompt.as_str(), asked.provider.as_deref(), asked.at), ("Подбери видеокарту", Some("claude"), 99));
        assert_eq!(asked.mode, "deep");
        assert_ne!(asked.id, deep_request.id);

        // Стёрли текст — запроса нет.
        let mut cleared = r.get(&item.id).unwrap().unwrap();
        cleared.content.ai = Some(AiRequest { prompt: "   ".into(), provider: None, id: "x".into(), at: 1,
                                              mode: "standard".into() });
        r.put(&cleared).unwrap();
        assert!(r.get(&item.id).unwrap().unwrap().content.ai.is_none());
        assert!(r.ai_ask_again(&item.id, 100).unwrap().is_none());
    }

    #[test]
    fn ai_answer_is_written_only_by_the_server() {
        let (r, _rx) = repo();
        let item = r.create("Собрать ПК", "", None, Priority::Normal, &[], &asking("Подбери БП"), 10).unwrap();
        r.mark_synced(&item.id, 3, item.updated_at).unwrap();
        let result = AiResult {
            request_id: item.content.ai.clone().unwrap().id,
            status: "done".into(),
            error: None,
            provider: Some("home".into()),
            updated_at: 20,
            answer: None,
        };
        r.set_ai_result(&item.id, Some(&result)).unwrap();
        let row = r.raw(&item.id).unwrap().unwrap();
        assert!(!row.dirty, "ответ сервера не ждёт отправки");
        assert_eq!(row.item.content.ai_result.as_ref(), Some(&result));

        // Экран прислал запись без ответа (или с чужим) — ответ остаётся серверным.
        let mut from_screen = row.item.clone();
        from_screen.content.ai_result = None;
        from_screen.title = "Правка".into();
        r.put(&from_screen).unwrap();
        assert_eq!(r.get(&item.id).unwrap().unwrap().content.ai_result, Some(result));
        // Новая запись с экрана не приносит ответа с собой.
        let forged = Content { ai_result: r.get(&item.id).unwrap().unwrap().content.ai_result, ..asking("x") };
        let fresh = r.create("Другая", "", None, Priority::Normal, &[], &forged, 11).unwrap();
        assert!(fresh.content.ai_result.is_none());
    }

    #[test]
    fn one_off_payment_becomes_the_expense_itself() {
        let (r, _rx) = repo();
        let content = Content { money: Some(vps()), ..Content::default() };
        let payment = r.create("Домен", "", Some(t("2026-12-24T07:00:00Z")), Priority::Normal, &[0], &content, 1).unwrap();
        let done = r.complete(&payment.id, 5).unwrap().unwrap();
        assert!(done.expense.is_none());
        assert_eq!(done.after.status, Status::Done);
        assert_eq!(done.after.content.money, Some(vps()));
    }

    #[test]
    fn expense_is_a_done_item_with_money() {
        let (r, _rx) = repo();
        let spent = t("2026-12-20T09:00:00Z");
        let money = Money { amount: 45050, currency: "RUB".into(), category: "other".into(), of: Some("x".into()) };
        let item = r.record_expense("  Такси  ", &money, spent, &[], 10).unwrap();
        assert_eq!(item.title, "Такси");
        assert_eq!((item.status, item.completed_at, item.deadline_at), (Status::Done, Some(spent), None));
        assert_eq!(item.content.money.as_ref().unwrap().of, None, "трата руками — не по платежу");
        assert!(r.record_expense("", &money, spent, &[], 10).is_err());
        assert!(r.record_expense("Ноль", &Money { amount: 0, ..money }, spent, &[], 10).is_err());
    }

    #[test]
    fn missed_time_gives_way_to_next_one_before_its_first_reminder() {
        let (r, _rx) = repo();
        let item = mondays(&r);
        // Понедельник прошёл, до окна следующего — далеко: ничего не меняется.
        assert!(r.advance_repeats(t("2026-12-22T10:00:00Z")).unwrap().is_empty());
        // За час и пять минут до следующего понедельника — пора.
        let now = t("2026-12-28T04:55:00Z");
        assert_eq!(r.advance_repeats(now).unwrap(), vec![item.id.clone()]);
        let row = r.raw(&item.id).unwrap().unwrap();
        assert!(row.dirty);
        assert_eq!(row.item.deadline_at, Some(t("2026-12-28T06:00:00Z")));
        assert_eq!(row.item.status, Status::Active, "новый раз — сегодня");
        assert!(!row.item.content.history[0].done, "в истории — пропуск");
        assert!(r.advance_repeats(now).unwrap().is_empty(), "второй раз — уже нечего сдвигать");
    }

    #[test]
    fn schedule_set_up_on_wrong_weekday_starts_on_the_right_one() {
        let (r, _rx) = repo();
        let wednesday = t("2026-12-23T06:00:00Z");
        let rule = repeat::Repeat { freq: repeat::Freq::Week, every: 1, days: vec![1, 5], anchor: wednesday };
        let content = Content { repeat: Some(rule.clone()), ..Content::default() };
        let item = r.create("Отчёт", "", Some(wednesday), Priority::Normal, &[0], &content, 1).unwrap();
        assert_eq!(item.deadline_at, Some(t("2026-12-25T06:00:00Z")), "с пятницы");
        // Перенесённый раз (якорь — не срок) остаётся, где его поставили.
        let moved = Item { deadline_at: Some(t("2026-12-30T06:00:00Z")), ..item.clone() };
        r.put(&moved).unwrap();
        assert_eq!(r.get(&item.id).unwrap().unwrap().deadline_at, Some(t("2026-12-30T06:00:00Z")));
        // Без срока повтора нет.
        r.put(&Item { deadline_at: None, ..item.clone() }).unwrap();
        assert!(r.get(&item.id).unwrap().unwrap().content.repeat.is_none());
    }

    #[test]
    fn calendar_gets_following_times() {
        let (r, _rx) = repo();
        let item = mondays(&r);
        let got = r.repeat_occurrences(t("2026-12-01T00:00:00Z"), t("2027-01-12T00:00:00Z")).unwrap();
        let times: Vec<i64> = got.iter().map(|(_, at)| *at).collect();
        assert_eq!(times, [t("2026-12-28T06:00:00Z"), t("2027-01-04T06:00:00Z"), t("2027-01-11T06:00:00Z")]);
        assert!(got.iter().all(|(id, _)| *id == item.id));
    }

    #[test]
    fn create_trims_and_cleans() {
        let (r, mut rx) = repo();
        let item = r.create("  Купить хлеб  ", "", None, Priority::Normal, &[60], &Content::default(), 1).unwrap();
        assert_eq!(item.title, "Купить хлеб");
        assert!(item.reminders.is_empty());
        assert!(matches!(rx.try_recv(), Ok(CoreEvent::Items { local: true, .. })));
        assert_eq!(r.unsent_count().unwrap(), 1);
    }

    #[test]
    fn snooze_does_not_mark_dirty() {
        let (r, _rx) = repo();
        let item = r.create("Позвонить", "", Some(10_000_000), Priority::Normal, &[0], &Content::default(), 1).unwrap();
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
        let local_only = r.create("a", "", None, Priority::Normal, &[], &Content::default(), 1).unwrap();
        let synced = r.create("b", "", None, Priority::Normal, &[], &Content::default(), 1).unwrap();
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
    fn content_from_server_is_merged_with_own_additions() {
        let (r, _rx) = repo();
        let item = r.create("Сборка", "", None, Priority::Normal, &[], &Content::default(), 1).unwrap();
        r.store.upsert(&ItemRow { item: item.clone(), rev: 4, dirty: false }).unwrap();
        // После обновления здесь успели добавить свой пункт и тег.
        let own = r.check_add(&item.id, "Свой пункт").unwrap().unwrap();
        r.modify_content(&item.id, |c| c.tags.push("пк".into())).unwrap();
        let server = Content {
            category_ids: vec!["cat".into()],
            tags: vec!["ПК".into()],
            checklist: vec![
                ChecklistEntry { id: "s1".into(), text: "Память".into(), done: true, position: 0 },
                ChecklistEntry { id: "s2".into(), text: "Блок питания".into(), done: false, position: 1 },
            ],
            attachments: Vec::new(),
            ..Content::default()
        };
        assert!(r.merge_content_from_server(&item.id, &server).unwrap());
        let row = r.raw(&item.id).unwrap().unwrap();
        let texts: Vec<&str> = row.item.content.checklist.iter().map(|e| e.text.as_str()).collect();
        assert_eq!(texts, ["Память", "Блок питания", "Свой пункт"]);
        assert_eq!(row.item.content.checklist.iter().map(|e| e.position).collect::<Vec<_>>(), [0, 1, 2]);
        assert!(row.item.content.checklist.iter().any(|e| e.id == own.id));
        assert_eq!(row.item.content.category_ids, ["cat"]);
        assert_eq!(row.item.content.tags, ["ПК"], "«ПК» и «пк» — один тег");
        assert!(row.dirty, "своя правка по-прежнему ждёт отправки");
        assert_eq!(row.rev, 4);
        // Повторно — ничего не меняется.
        assert!(!r.merge_content_from_server(&item.id, &server).unwrap());

        // Версия сервера целиком — запись при этом не правится.
        r.set_content_from_server(&item.id, &Content::default()).unwrap();
        let row = r.raw(&item.id).unwrap().unwrap();
        assert!(row.item.content.checklist.is_empty() && row.rev == 4);
    }

    #[test]
    fn ai_mode_comes_from_the_server_on_upgrade() {
        let (r, _rx) = repo();
        let item = r.create("Сборка", "", None, Priority::Normal, &[], &asking("Разбери подробно"), 1).unwrap();
        let mine = item.content.ai.clone().unwrap();
        // Версия до 0.8.1 не знала режима: у того же запроса он — серверный.
        let deep = AiRequest { mode: "deep".into(), ..mine.clone() };
        let server = Content { ai: Some(deep.clone()), ..Content::default() };
        assert!(r.merge_content_from_server(&item.id, &server).unwrap());
        assert_eq!(r.get(&item.id).unwrap().unwrap().content.ai, Some(deep));
        // Другой запрос сервера свой не вытесняет: его задали здесь уже после обновления.
        let other = Content { ai: Some(AiRequest { id: "чужой".into(), ..mine.clone() }), ..Content::default() };
        assert!(!r.merge_content_from_server(&item.id, &other).unwrap());
        assert_eq!(r.get(&item.id).unwrap().unwrap().content.ai.unwrap().id, mine.id);
    }

    #[test]
    fn pinning_is_an_edit_and_survives_the_upgrade() {
        let (r, _rx) = repo();
        let item = r.create("Отчёт", "", None, Priority::Normal, &[], &Content::default(), 1).unwrap();
        r.mark_synced(&item.id, 2, item.updated_at).unwrap();
        r.set_pinned(&item.id, true, 5).unwrap();
        let row = r.raw(&item.id).unwrap().unwrap();
        assert!(row.item.content.pinned && row.dirty, "закрепление — правка, она уйдёт на сервер");
        assert_eq!(row.item.updated_at, 5);
        r.set_pinned(&item.id, false, 6).unwrap();
        assert!(!r.get(&item.id).unwrap().unwrap().content.pinned);

        // Переход на 0.10.0: закрепили на другом устройстве — закреплена и здесь.
        let other = r.create("Счёт", "", None, Priority::Normal, &[], &Content::default(), 1).unwrap();
        let server = Content { pinned: true, ..Content::default() };
        assert!(r.merge_content_from_server(&other.id, &server).unwrap());
        assert!(r.get(&other.id).unwrap().unwrap().content.pinned);
    }

    #[test]
    fn rekey_moves_item_to_new_id() {
        let (r, _rx) = repo();
        let item = r.create("a", "", None, Priority::Normal, &[], &Content::default(), 1).unwrap();
        r.mark_synced(&item.id, 3, item.updated_at).unwrap();
        let fresh = r.rekey(&item.id).unwrap().unwrap();
        assert!(r.get(&item.id).unwrap().is_none());
        let row = r.raw(&fresh).unwrap().unwrap();
        assert_eq!((row.rev, row.dirty, row.item.title.as_str()), (0, true, "a"));
    }
}
