//! Формат обмена с сервером (server/fmn/schemas.py, раздел «синхронизация»).
//! Время уходит в UTC с «Z», а принимается в любом поясе.

use serde_json::{json, Value};

use crate::model::{Alert, Attachment, Category, ChecklistEntry, Content, Item, Money, Priority, Status};
use crate::reminders::{self, QuietHours};
use crate::repeat::{Freq, HistoryEntry, Repeat};
use crate::time;

/// Запись в том виде, в каком её отдаёт сервер. `json` — исходный текст: он же база для следующей правки.
#[derive(Clone, Debug, PartialEq)]
pub struct ServerItem {
    pub id: String,
    pub title: String,
    pub body: String,
    pub deadline_at: Option<i64>,
    pub status: Status,
    pub priority: Priority,
    pub reminders: Vec<i32>,
    pub created_at: i64,
    pub updated_at: i64,
    pub completed_at: Option<i64>,
    pub deleted_at: Option<i64>,
    pub rev: i64,
    pub updated_by: Option<String>,
    pub content: Content,
    pub json: String,
}

impl ServerItem {
    /// Запись по версии сервера; повтор звонка — только местный, он сохраняется.
    pub fn to_item(&self, local: Option<&Item>) -> Item {
        Item {
            id: self.id.clone(),
            title: self.title.clone(),
            body: self.body.clone(),
            deadline_at: self.deadline_at,
            status: self.status,
            priority: self.priority,
            reminders: if self.deadline_at.is_none() { Vec::new() } else { reminders::clean(&self.reminders) },
            created_at: self.created_at,
            updated_at: self.updated_at,
            completed_at: self.completed_at,
            deleted_at: self.deleted_at,
            snooze_at: local.and_then(|l| l.snooze_at),
            content: self.content.clone(),
        }
    }
}

/// Что стало с правкой категории (server/fmn/schemas.py, CategoryResult).
#[derive(Clone, Debug, PartialEq)]
pub struct CategoryResultEntry {
    pub id: String,
    pub result: String,
    pub category: Option<Category>,
    pub detail: Option<String>,
}

#[derive(Clone, Debug, PartialEq)]
pub struct SyncResultEntry {
    pub id: String,
    pub result: String,
    pub rev: Option<i64>,
    pub item: Option<ServerItem>,
    pub detail: Option<String>,
}

#[derive(Clone, Debug, PartialEq)]
pub struct SyncReply {
    pub instance_id: String,
    pub reset: bool,
    pub results: Vec<SyncResultEntry>,
    pub deletion_results: Vec<SyncResultEntry>,
    pub items: Vec<ServerItem>,
    pub deleted: Vec<String>,
    pub cursor: String,
    pub more: bool,
    pub quiet: Option<QuietHours>,
    pub category_results: Vec<CategoryResultEntry>,
    /// Весь список категорий — только если он поменялся с прошлого раза.
    pub categories: Option<Vec<Category>>,
    pub categories_tag: String,
}

#[derive(Clone, Debug, PartialEq)]
pub struct RemoteAck {
    pub action: String,
    pub device: Option<String>,
}

#[derive(Clone, Debug, PartialEq)]
pub struct AckState {
    pub gone: bool,
    pub status: Option<Status>,
    pub deleted: bool,
    pub acks: Vec<RemoteAck>,
}

impl AckState {
    /// Ответили ли на звонок где-то ещё — тогда он гаснет и здесь.
    ///
    /// «Такой записи на сервере нет» что-то значит, только если сервер её уже
    /// видел: новая запись, созданная без связи, могла ещё не доехать.
    pub fn answered_elsewhere(&self, known_to_server: bool) -> bool {
        (self.gone && known_to_server)
            || self.deleted
            || self.status.is_some_and(|s| !s.is_open())
            || self.acks.iter().any(|a| a.action != "shown")
    }
}

#[derive(Clone, Debug, PartialEq, serde::Serialize)]
#[serde(rename_all = "camelCase")]
pub struct RemoteDevice {
    pub id: String,
    pub name: String,
    pub platform: String,
    pub last_seen_at: Option<i64>,
    pub current: bool,
}

/// Лента календаря: включена ли, когда и откуда её забирали последний раз.
#[derive(Clone, Debug, Default, PartialEq, serde::Serialize)]
#[serde(rename_all = "camelCase")]
pub struct FeedState {
    pub enabled: bool,
    pub created_at: Option<i64>,
    pub last_fetched_at: Option<i64>,
    pub last_fetched_from: Option<String>,
    pub fetch_count: i64,
}

/// Telegram (этап 6): настроен ли бот на сервере, привязан ли чат, что присылать.
#[derive(Clone, Debug, PartialEq, Eq, serde::Serialize, serde::Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct TelegramSettings {
    pub payments: bool,
    pub tasks: bool,
    pub summary: bool,
    /// «09:00».
    pub summary_at: String,
}

impl Default for TelegramSettings {
    fn default() -> Self {
        TelegramSettings { payments: true, tasks: true, summary: true, summary_at: "09:00".into() }
    }
}

#[derive(Clone, Debug, Default, PartialEq, Eq, serde::Serialize)]
#[serde(rename_all = "camelCase")]
pub struct TelegramState {
    pub available: bool,
    pub bot: Option<String>,
    pub linked: bool,
    pub settings: TelegramSettings,
}

pub fn parse_telegram_state(o: &Value) -> TelegramState {
    let s = o.get("settings").cloned().unwrap_or(Value::Null);
    let flag = |key: &str| s.get(key).and_then(Value::as_bool).unwrap_or(true);
    TelegramState {
        available: o.get("available").and_then(Value::as_bool).unwrap_or(false),
        bot: str_of(o, "bot"),
        linked: o.get("linked").and_then(Value::as_bool).unwrap_or(false),
        settings: TelegramSettings {
            payments: flag("payments"),
            tasks: flag("tasks"),
            summary: flag("summary"),
            // Сервер присылает «09:00:00» — секунды не нужны.
            summary_at: str_of(&s, "summary_at").map(|t| t.chars().take(5).collect()).unwrap_or_else(|| "09:00".into()),
        },
    }
}

pub fn telegram_settings_json(s: &TelegramSettings) -> Value {
    json!({"payments": s.payments, "tasks": s.tasks, "summary": s.summary, "summary_at": s.summary_at})
}

/// Итог переноса из платёжного бота.
#[derive(Clone, Debug, Default, PartialEq, Eq, serde::Serialize)]
#[serde(rename_all = "camelCase")]
pub struct ImportResult {
    pub payments: i64,
    pub expenses: i64,
    pub skipped: i64,
    pub problems: Vec<String>,
}

pub fn parse_import_result(o: &Value) -> ImportResult {
    let n = |key: &str| o.get(key).and_then(Value::as_i64).unwrap_or(0);
    ImportResult { payments: n("payments"), expenses: n("expenses"), skipped: n("skipped"), problems: strings(o, "problems") }
}

pub fn parse_feed_state(o: &Value) -> FeedState {
    FeedState {
        enabled: o.get("enabled").and_then(Value::as_bool).unwrap_or(false),
        created_at: moment(o, "created_at").ok().flatten(),
        last_fetched_at: moment(o, "last_fetched_at").ok().flatten(),
        last_fetched_from: str_of(o, "last_fetched_from"),
        fetch_count: o.get("fetch_count").and_then(Value::as_i64).unwrap_or(0),
    }
}

#[derive(Debug, thiserror::Error)]
#[error("ответ сервера не разобран: {0}")]
pub struct ProtocolError(pub String);

type R<T> = Result<T, ProtocolError>;

fn bad(what: &str) -> ProtocolError {
    ProtocolError(what.to_string())
}

fn str_of(o: &Value, key: &str) -> Option<String> {
    o.get(key).and_then(Value::as_str).map(str::to_string)
}

fn req_str(o: &Value, key: &str) -> R<String> {
    str_of(o, key).ok_or_else(|| bad(key))
}

fn moment(o: &Value, key: &str) -> R<Option<i64>> {
    match o.get(key) {
        None | Some(Value::Null) => Ok(None),
        Some(Value::String(s)) => time::parse_iso(s).map(Some).ok_or_else(|| bad(key)),
        Some(_) => Err(bad(key)),
    }
}

fn req_moment(o: &Value, key: &str) -> R<i64> {
    moment(o, key)?.ok_or_else(|| bad(key))
}

/// Запись этого устройства для сервера.
pub fn item_json(item: &Item) -> Value {
    let c = &item.content;
    json!({
        "id": item.id,
        "title": item.title,
        "body": item.body,
        "deadline_at": item.deadline_at.map(time::iso),
        "status": item.status.wire(),
        "priority": item.priority.wire(),
        "reminders": if item.deadline_at.is_none() { Vec::new() } else { item.reminders.clone() },
        "created_at": time::iso(item.created_at),
        "completed_at": item.completed_at.map(time::iso),
        "deleted_at": item.deleted_at.map(time::iso),
        "category_ids": c.category_ids,
        "tags": c.tags,
        "checklist": c.checklist.iter().map(|e| json!({
            "id": e.id, "text": e.text, "done": e.done, "position": e.position,
        })).collect::<Vec<_>>(),
        "attachments": c.attachments.iter().map(|a| json!({
            "id": a.id, "name": a.name, "mime": a.mime, "size": a.size, "sha256": a.sha256,
            "created_at": time::iso(a.created_at),
        })).collect::<Vec<_>>(),
        // Без срока повтора не бывает — так же считает и сервер.
        "repeat": c.repeat.as_ref().filter(|_| item.deadline_at.is_some()).map(repeat_json),
        "history": c.history.iter().map(|h| json!({
            "at": time::iso(h.at), "done": h.done, "when": time::iso(h.when),
        })).collect::<Vec<_>>(),
        // Этап 6: null — «без суммы».
        "money": c.money.as_ref().map(|m| json!({
            "amount": m.amount, "currency": m.currency, "category": m.category, "of": m.of,
        })),
        "alert": c.alert.wire(),
    })
}

fn parse_money(o: &Value) -> Option<Money> {
    let m = o.get("money").filter(|m| m.is_object())?;
    Money {
        amount: m.get("amount").and_then(Value::as_i64)?,
        currency: str_of(m, "currency").unwrap_or_else(|| "RUB".into()),
        category: str_of(m, "category").unwrap_or_else(|| "other".into()),
        of: str_of(m, "of"),
    }
    .cleaned()
}

pub fn repeat_json(rule: &Repeat) -> Value {
    json!({"freq": rule.freq.wire(), "every": rule.every, "days": rule.days, "anchor": time::iso(rule.anchor)})
}

fn parse_repeat(o: &Value) -> Option<Repeat> {
    let r = o.get("repeat").filter(|r| r.is_object())?;
    Some(
        Repeat {
            freq: Freq::from_wire(r.get("freq")?.as_str()?)?,
            every: r.get("every").and_then(Value::as_u64).unwrap_or(1).min(u64::from(u32::MAX)) as u32,
            days: r
                .get("days")
                .and_then(Value::as_array)
                .map(|a| a.iter().filter_map(Value::as_u64).map(|d| d.min(8) as u32).collect())
                .unwrap_or_default(),
            anchor: moment(r, "anchor").ok().flatten()?,
        }
        .cleaned(),
    )
}

fn parse_history(o: &Value) -> Vec<HistoryEntry> {
    o.get("history")
        .and_then(Value::as_array)
        .map(|a| {
            a.iter()
                .filter_map(|e| {
                    Some(HistoryEntry {
                        at: moment(e, "at").ok().flatten()?,
                        done: e.get("done").and_then(Value::as_bool)?,
                        when: moment(e, "when").ok().flatten()?,
                    })
                })
                .collect()
        })
        .unwrap_or_default()
}

pub fn category_json(category: &Category) -> Value {
    json!({"id": category.id, "name": category.name, "color": category.color, "position": category.position})
}

fn strings(o: &Value, key: &str) -> Vec<String> {
    o.get(key)
        .and_then(Value::as_array)
        .map(|a| a.iter().filter_map(Value::as_str).map(str::to_string).collect())
        .unwrap_or_default()
}

/// Поля этапов 4–6. У записи от сервера до этапа (и у баз, сохранённых тогда) их нет — пусто.
/// Годится и для баз в виде устройства (без ревизии и времени правки).
pub fn parse_content(o: &Value) -> Content {
    let checklist = o
        .get("checklist")
        .and_then(Value::as_array)
        .map(|a| {
            a.iter()
                .filter_map(|e| {
                    Some(ChecklistEntry {
                        id: str_of(e, "id")?,
                        text: str_of(e, "text")?,
                        done: e.get("done").and_then(Value::as_bool).unwrap_or(false),
                        position: e.get("position").and_then(Value::as_i64).unwrap_or(0) as i32,
                    })
                })
                .collect()
        })
        .unwrap_or_default();
    let attachments = o
        .get("attachments")
        .and_then(Value::as_array)
        .map(|a| {
            a.iter()
                .filter_map(|e| {
                    Some(Attachment {
                        id: str_of(e, "id")?,
                        name: str_of(e, "name")?,
                        mime: str_of(e, "mime").unwrap_or_else(|| "application/octet-stream".into()),
                        size: e.get("size").and_then(Value::as_i64)?,
                        sha256: str_of(e, "sha256").unwrap_or_default(),
                        created_at: moment(e, "created_at").ok().flatten()?,
                        uploaded: e.get("uploaded").and_then(Value::as_bool).unwrap_or(false),
                    })
                })
                .collect()
        })
        .unwrap_or_default();
    Content {
        category_ids: strings(o, "category_ids"),
        tags: strings(o, "tags"),
        checklist,
        attachments,
        repeat: parse_repeat(o),
        history: crate::repeat::clean_history(&parse_history(o)),
        money: parse_money(o),
        alert: o.get("alert").and_then(Value::as_str).map(Alert::from_wire).unwrap_or_default(),
    }
}

fn parse_category(o: &Value) -> Option<Category> {
    Some(Category {
        id: str_of(o, "id")?,
        name: str_of(o, "name")?,
        color: str_of(o, "color").unwrap_or_else(|| crate::model::DEFAULT_CATEGORY_COLOR.into()),
        position: o.get("position").and_then(Value::as_i64).unwrap_or(0) as i32,
    })
}

pub fn parse_item(o: &Value) -> R<ServerItem> {
    let reminders = o
        .get("reminders")
        .and_then(Value::as_array)
        .map(|a| a.iter().filter_map(Value::as_i64).map(|v| v as i32).collect())
        .unwrap_or_default();
    Ok(ServerItem {
        id: req_str(o, "id")?,
        title: req_str(o, "title")?,
        body: str_of(o, "body").unwrap_or_default(),
        deadline_at: moment(o, "deadline_at")?,
        status: Status::from_wire(&req_str(o, "status")?),
        priority: Priority::from_wire(&req_str(o, "priority")?),
        reminders,
        created_at: req_moment(o, "created_at")?,
        updated_at: req_moment(o, "updated_at")?,
        completed_at: moment(o, "completed_at")?,
        deleted_at: moment(o, "deleted_at")?,
        rev: o.get("rev").and_then(Value::as_i64).ok_or_else(|| bad("rev"))?,
        updated_by: str_of(o, "updated_by"),
        content: parse_content(o),
        json: o.to_string(),
    })
}

pub fn parse_item_text(text: &str) -> R<ServerItem> {
    let value: Value = serde_json::from_str(text).map_err(|e| ProtocolError(e.to_string()))?;
    parse_item(&value)
}

fn parse_results(v: Option<&Value>) -> R<Vec<SyncResultEntry>> {
    let Some(array) = v.and_then(Value::as_array) else { return Ok(Vec::new()) };
    array
        .iter()
        .map(|o| {
            Ok(SyncResultEntry {
                id: req_str(o, "id")?,
                result: req_str(o, "result")?,
                rev: o.get("rev").and_then(Value::as_i64),
                item: match o.get("item") {
                    Some(item @ Value::Object(_)) => Some(parse_item(item)?),
                    _ => None,
                },
                detail: str_of(o, "detail"),
            })
        })
        .collect()
}

pub fn parse_reply(o: &Value) -> R<SyncReply> {
    let items = match o.get("items").and_then(Value::as_array) {
        Some(a) => a.iter().map(parse_item).collect::<R<Vec<_>>>()?,
        None => Vec::new(),
    };
    let deleted = o
        .get("deleted")
        .and_then(Value::as_array)
        .map(|a| a.iter().filter_map(Value::as_str).map(str::to_string).collect())
        .unwrap_or_default();
    let quiet = o.get("settings").filter(|s| s.is_object()).and_then(|s| {
        Some(QuietHours {
            enabled: s.get("quiet_enabled")?.as_bool()?,
            from: time::parse_hhmm(s.get("quiet_from")?.as_str()?)?,
            to: time::parse_hhmm(s.get("quiet_to")?.as_str()?)?,
        })
    });
    Ok(SyncReply {
        instance_id: req_str(o, "instance_id")?,
        reset: o.get("reset").and_then(Value::as_bool).unwrap_or(false),
        results: parse_results(o.get("results"))?,
        deletion_results: parse_results(o.get("deletion_results"))?,
        items,
        deleted,
        cursor: req_str(o, "cursor")?,
        more: o.get("more").and_then(Value::as_bool).unwrap_or(false),
        quiet,
        category_results: o
            .get("category_results")
            .and_then(Value::as_array)
            .map(|a| {
                a.iter()
                    .filter_map(|r| {
                        Some(CategoryResultEntry {
                            id: str_of(r, "id")?,
                            result: str_of(r, "result")?,
                            category: r.get("category").and_then(parse_category),
                            detail: str_of(r, "detail"),
                        })
                    })
                    .collect()
            })
            .unwrap_or_default(),
        categories: o
            .get("categories")
            .and_then(Value::as_array)
            .map(|a| a.iter().filter_map(parse_category).collect()),
        categories_tag: str_of(o, "categories_tag").unwrap_or_default(),
    })
}

pub fn parse_ack_state(o: &Value) -> AckState {
    AckState {
        gone: o.get("gone").and_then(Value::as_bool).unwrap_or(false),
        status: str_of(o, "status").map(|s| Status::from_wire(&s)),
        deleted: o.get("deleted").and_then(Value::as_bool).unwrap_or(false),
        acks: o
            .get("acks")
            .and_then(Value::as_array)
            .map(|a| {
                a.iter()
                    .filter_map(|x| Some(RemoteAck { action: str_of(x, "action")?, device: str_of(x, "device") }))
                    .collect()
            })
            .unwrap_or_default(),
    }
}

pub fn parse_devices(v: &Value) -> Vec<RemoteDevice> {
    v.as_array()
        .map(|a| {
            a.iter()
                .filter_map(|o| {
                    Some(RemoteDevice {
                        id: str_of(o, "id")?,
                        name: str_of(o, "name").unwrap_or_default(),
                        platform: str_of(o, "platform").unwrap_or_else(|| "other".into()),
                        last_seen_at: moment(o, "last_seen_at").ok().flatten(),
                        current: o.get("current").and_then(Value::as_bool).unwrap_or(false),
                    })
                })
                .collect()
        })
        .unwrap_or_default()
}

#[cfg(test)]
mod tests {
    use super::*;

    /// Образец снят с настоящего сервера (тот же, что в ProtocolTest телефона).
    const REPLY: &str = r#"
        {"instance_id": "7b057bde-f021-470f-8aef-b4f8d1fc5916", "reset": false,
         "results": [
           {"id": "abc2bb03-3977-44bb-b5a7-9c6f6136dca2", "result": "ok", "rev": 4, "item": null, "detail": null},
           {"id": "11111111-2222-4333-8444-555555555555", "result": "conflict", "rev": 7,
            "item": {"id": "11111111-2222-4333-8444-555555555555", "title": "Версия ПК", "body": "", "deadline_at": null,
                     "status": "planned", "priority": "normal", "reminders": [], "created_at": "2026-12-17T10:00:00Z",
                     "updated_at": "2026-12-17T11:00:00.500000Z", "completed_at": null, "deleted_at": null, "rev": 7, "updated_by": "ПК"},
            "detail": "title"},
           {"id": "99999999-2222-4333-8444-555555555555", "result": "conflict", "rev": null, "item": null,
            "detail": "удалена навсегда на другом устройстве"}],
         "deletion_results": [{"id": "5da42f30-d3fe-416f-83f3-3af7e0d7ff57", "result": "gone", "rev": null, "item": null, "detail": null}],
         "items": [{"id": "abc2bb03-3977-44bb-b5a7-9c6f6136dca2", "title": "Сдать отчёт «Q4» / \"срочно\"",
                    "body": "строка 1\nстрока 2", "deadline_at": "2026-12-18T09:00:00Z", "status": "active",
                    "priority": "critical", "reminders": [60, 15, 0], "created_at": "2026-12-17T10:15:30.123000Z",
                    "updated_at": "2026-12-17T23:35:43.438552Z", "completed_at": null, "deleted_at": null,
                    "rev": 4, "updated_by": "Телефон"}],
         "deleted": ["0e5b6c1a-1111-4222-8333-944455556666"],
         "cursor": "2026-12-17T23:33:36.203917+00:00|00000000-0000-0000-0000-000000000000",
         "more": false,
         "settings": {"timezone": "Europe/Moscow", "quiet_enabled": true, "quiet_from": "23:30:00", "quiet_to": "06:45:00"}}
    "#;

    #[test]
    fn reply_is_parsed_completely() {
        let r = parse_reply(&serde_json::from_str(REPLY).unwrap()).unwrap();
        assert_eq!(r.results.len(), 3);
        assert_eq!((r.results[0].result.as_str(), r.results[0].rev), ("ok", Some(4)));
        assert_eq!(r.results[1].item.as_ref().unwrap().updated_by.as_deref(), Some("ПК"));
        assert!(r.results[2].item.is_none() && r.results[2].rev.is_none());
        assert_eq!(r.deletion_results[0].result, "gone");
        assert_eq!(r.deleted, vec!["0e5b6c1a-1111-4222-8333-944455556666".to_string()]);
        let q = r.quiet.unwrap();
        assert_eq!((time::hhmm(q.from), time::hhmm(q.to)), ("23:30".into(), "06:45".into()));
        let item = &r.items[0];
        assert_eq!(item.title, "Сдать отчёт «Q4» / \"срочно\"");
        assert_eq!(item.body, "строка 1\nстрока 2");
        assert_eq!(item.created_at, time::parse_iso("2026-12-17T10:15:30.123Z").unwrap());
        assert_eq!((item.status, item.priority), (Status::Active, Priority::Critical));
        // Исходный текст — база следующей правки.
        assert_eq!(parse_item_text(&item.json).unwrap(), *item);
    }

    #[test]
    fn item_goes_out_in_server_format() {
        let item = Item {
            id: "a".into(),
            title: "Купить хлеб".into(),
            body: String::new(),
            deadline_at: time::parse_iso("2026-12-18T09:00:00Z"),
            status: Status::Planned,
            priority: Priority::High,
            reminders: vec![60, 0],
            created_at: time::parse_iso("2026-12-17T10:15:30.123Z").unwrap(),
            updated_at: 0,
            completed_at: None,
            deleted_at: None,
            snooze_at: Some(5),
            content: Default::default(),
        };
        let v = item_json(&item);
        assert_eq!(v["deadline_at"], "2026-12-18T09:00:00.000Z");
        assert_eq!(v["created_at"], "2026-12-17T10:15:30.123Z");
        assert_eq!(v["priority"], "high");
        assert!(v["completed_at"].is_null());
        assert!(v.get("snooze_at").is_none() && v.get("snoozeAt").is_none());
        let note = Item { deadline_at: None, ..item };
        assert_eq!(item_json(&note)["reminders"], json!([]));
    }

    fn sample_item() -> Item {
        Item {
            id: "a".into(),
            title: "VPS Timeweb".into(),
            body: String::new(),
            deadline_at: time::parse_iso("2026-12-24T07:00:00Z"),
            status: Status::Planned,
            priority: Priority::Normal,
            reminders: vec![4320, 1440, 0],
            created_at: time::parse_iso("2026-12-17T10:15:30.123Z").unwrap(),
            updated_at: 0,
            completed_at: None,
            deleted_at: None,
            snooze_at: None,
            content: Content::default(),
        }
    }

    #[test]
    fn money_and_alert_go_out_and_come_back() {
        let money = crate::model::Money { amount: 59000, currency: "RUB".into(), category: "server".into(), of: None };
        let content = Content { money: Some(money.clone()), alert: Alert::Quiet, ..Content::default() };
        let item = Item { content, ..sample_item() };
        let v = item_json(&item);
        assert_eq!(v["money"], json!({"amount": 59000, "currency": "RUB", "category": "server", "of": null}));
        assert_eq!(v["alert"], "quiet");
        let back = parse_content(&v);
        assert_eq!((back.money, back.alert), (Some(money), Alert::Quiet));
        // Запись без суммы: null и «звонком»; от сервера до этапа 6 — так же.
        assert!(item_json(&sample_item())["money"].is_null());
        let old = parse_content(&json!({"title": "x"}));
        assert!(old.money.is_none() && old.alert == Alert::Ring);
        // Чужая валюта и статья — рубли и «Другое», нулевая сумма — суммы нет.
        let odd = parse_content(&json!({"money": {"amount": 100, "currency": "GBP", "category": "casino"}}));
        assert_eq!(odd.money.map(|m| (m.currency, m.category)), Some(("RUB".into(), "other".into())));
        assert!(parse_content(&json!({"money": {"amount": 0}})).money.is_none());
    }

    #[test]
    fn repeat_and_history_go_out_and_come_back() {
        let monday = time::parse_iso("2026-12-21T06:00:00Z").unwrap();
        let content = Content {
            repeat: Some(Repeat { freq: Freq::Week, every: 2, days: vec![5, 1], anchor: monday }),
            history: vec![HistoryEntry { at: monday - 7 * time::DAY, done: true, when: monday - 7 * time::DAY + 60_000 }],
            ..Content::default()
        };
        let item = Item {
            id: "a".into(),
            title: "Проверить бэкапы".into(),
            body: String::new(),
            deadline_at: Some(monday),
            status: Status::Planned,
            priority: Priority::Normal,
            reminders: vec![60],
            created_at: monday - time::DAY,
            updated_at: 0,
            completed_at: None,
            deleted_at: None,
            snooze_at: None,
            content: content.cleaned(),
        };
        let v = item_json(&item);
        assert_eq!(v["repeat"], json!({"freq": "week", "every": 2, "days": [1, 5], "anchor": "2026-12-21T06:00:00.000Z"}));
        assert_eq!(v["history"][0]["done"], true);
        let back = parse_content(&v);
        assert_eq!((back.repeat, back.history), (item.content.repeat.clone(), item.content.history.clone()));
        // Без срока повтор не уходит, а запись от сервера до этапа 5 — без повтора и истории.
        assert!(item_json(&Item { deadline_at: None, ..item })["repeat"].is_null());
        let old = parse_content(&json!({"category_ids": [], "tags": []}));
        assert!(old.repeat.is_none() && old.history.is_empty());
    }

    #[test]
    fn ring_is_answered_only_by_real_answers() {
        let open = AckState { gone: false, status: Some(Status::Planned), deleted: false, acks: vec![] };
        assert!(!open.answered_elsewhere(true));
        let shown = AckState { acks: vec![RemoteAck { action: "shown".into(), device: None }], ..open.clone() };
        assert!(!shown.answered_elsewhere(true));
        let snoozed = AckState { acks: vec![RemoteAck { action: "snooze".into(), device: None }], ..open.clone() };
        assert!(snoozed.answered_elsewhere(true));
        assert!(AckState { status: Some(Status::Done), ..open.clone() }.answered_elsewhere(true));
        let gone = AckState { gone: true, status: None, deleted: false, acks: vec![] };
        assert!(gone.answered_elsewhere(true) && !gone.answered_elsewhere(false));
    }
}
