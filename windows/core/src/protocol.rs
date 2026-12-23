//! Формат обмена с сервером (server/fmn/schemas.py, раздел «синхронизация»).
//! Время уходит в UTC с «Z», а принимается в любом поясе.

use serde_json::{json, Value};

use crate::model::{
    AiAnswer, AiRequest, AiResult, Alert, Attachment, Category, ChecklistEntry, Content, Item, Money, Priority,
    ServerInfo, Status,
};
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
    /// Ответы ИИ (этап 7).
    #[serde(default = "yes")]
    pub ai: bool,
}

fn yes() -> bool {
    true
}

impl Default for TelegramSettings {
    fn default() -> Self {
        TelegramSettings { payments: true, tasks: true, summary: true, summary_at: "09:00".into(), ai: true }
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
            ai: flag("ai"),
        },
    }
}

pub fn telegram_settings_json(s: &TelegramSettings) -> Value {
    json!({"payments": s.payments, "tasks": s.tasks, "summary": s.summary, "summary_at": s.summary_at, "ai": s.ai})
}

/// ИИ (этап 7): провайдер в настройках. Ключ сюда не приходит никогда — только «задан».
#[derive(Clone, Debug, Default, PartialEq, Eq, serde::Serialize)]
#[serde(rename_all = "camelCase")]
pub struct AiProvider {
    pub id: String,
    pub kind: String,
    pub title: String,
    pub base_url: String,
    pub model: String,
    pub key_set: bool,
    /// Готов к работе: есть адрес, модель и (у облака) ключ.
    pub ready: bool,
    /// Свой сервер: адрес и название задаёт пользователь.
    pub custom: bool,
}

#[derive(Clone, Debug, Default, PartialEq, Eq, serde::Serialize)]
#[serde(rename_all = "camelCase")]
pub struct AiState {
    /// Владелец сервера включил ИИ этому пользователю (fmn ai-enable).
    pub enabled: bool,
    pub default_provider: String,
    pub providers: Vec<AiProvider>,
    pub per_hour: i64,
}

pub fn parse_ai_state(o: &Value) -> AiState {
    let providers = o
        .get("providers")
        .and_then(Value::as_array)
        .map(|a| {
            a.iter()
                .filter_map(|p| {
                    let flag = |key: &str| p.get(key).and_then(Value::as_bool).unwrap_or(false);
                    Some(AiProvider {
                        id: str_of(p, "id")?,
                        kind: str_of(p, "kind").unwrap_or_else(|| "openai".into()),
                        title: str_of(p, "title").unwrap_or_default(),
                        base_url: str_of(p, "base_url").unwrap_or_default(),
                        model: str_of(p, "model").unwrap_or_default(),
                        key_set: flag("key_set"),
                        ready: flag("ready"),
                        custom: flag("custom"),
                    })
                })
                .collect()
        })
        .unwrap_or_default();
    AiState {
        enabled: o.get("enabled").and_then(Value::as_bool).unwrap_or(false),
        default_provider: str_of(o, "default_provider").unwrap_or_else(|| "home".into()),
        providers,
        per_hour: o.get("per_hour").and_then(Value::as_i64).unwrap_or(0),
    }
}

/// Выпуск в канале обновлений (0.9.0): что лежит на сервере для этой программы.
/// Подпись и сам файл берёт программа обновления Tauri — здесь только то, что
/// нужно экрану: есть ли новая версия и что в ней.
#[derive(Clone, Debug, PartialEq, Eq, serde::Serialize)]
#[serde(rename_all = "camelCase")]
pub struct ReleaseInfo {
    pub version: String,
    pub build: i64,
    pub notes: String,
    pub size: i64,
    pub url: String,
    pub published_at: Option<i64>,
}

/// Выпуск из ответа сервера. Версия не из трёх чисел или нет адреса — не выпуск.
pub fn parse_release(o: &Value) -> Option<ReleaseInfo> {
    let version = str_of(o, "version").filter(|v| version_parts(v).is_some())?;
    Some(ReleaseInfo {
        version,
        build: o.get("build").and_then(Value::as_i64).filter(|b| *b > 0)?,
        notes: str_of(o, "notes").unwrap_or_default().chars().take(2000).collect(),
        size: o.get("size").and_then(Value::as_i64).unwrap_or(0).max(0),
        url: str_of(o, "url").filter(|u| u.starts_with("https://") || u.starts_with("http://"))?,
        published_at: moment(o, "pub_date").ok().flatten(),
    })
}

/// Версия — три числа через точку: «0.9.0».
fn version_parts(version: &str) -> Option<(u64, u64, u64)> {
    let mut parts = version.trim().split('.');
    let mut next = || parts.next().and_then(|p| if p.is_empty() || p.len() > 6 { None } else { p.parse::<u64>().ok() });
    let triple = (next()?, next()?, next()?);
    if parts.next().is_some() {
        return None;
    }
    Some(triple)
}

/// Новее ли выпуск, чем установленная версия, — по трём числам: 0.10.0 новее 0.9.9.
pub fn newer_version(installed: &str, offered: &str) -> bool {
    matches!((version_parts(installed), version_parts(offered)), (Some(a), Some(b)) if b > a)
}

/// Правка провайдера: что не передано — не меняется. Ключ: None — не трогать,
/// Some("") — убрать, иначе — новый.
#[derive(Clone, Debug, Default, PartialEq, Eq, serde::Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct AiProviderChange {
    #[serde(default)]
    pub title: Option<String>,
    #[serde(default)]
    pub base_url: Option<String>,
    #[serde(default)]
    pub model: Option<String>,
    #[serde(default)]
    pub key: Option<String>,
}

pub fn ai_provider_json(change: &AiProviderChange) -> Value {
    let mut o = serde_json::Map::new();
    if let Some(v) = &change.title {
        o.insert("title".into(), json!(v));
    }
    if let Some(v) = &change.base_url {
        o.insert("base_url".into(), json!(v));
    }
    if let Some(v) = &change.model {
        o.insert("model".into(), json!(v));
    }
    if let Some(v) = &change.key {
        o.insert("key".into(), json!(v));
    }
    Value::Object(o)
}

/// Итог кнопки «Проверить».
#[derive(Clone, Debug, Default, PartialEq, Eq, serde::Serialize)]
#[serde(rename_all = "camelCase")]
pub struct AiTestResult {
    pub ok: bool,
    pub text: Option<String>,
    pub model: Option<String>,
    pub ms: Option<i64>,
    pub error: Option<String>,
}

pub fn parse_ai_test(o: &Value) -> AiTestResult {
    AiTestResult {
        ok: o.get("ok").and_then(Value::as_bool).unwrap_or(false),
        text: str_of(o, "text"),
        model: str_of(o, "model"),
        ms: o.get("ms").and_then(Value::as_i64),
        error: str_of(o, "error"),
    }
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
        // Этап 7: null — «запроса к ИИ нет». Ответ (ai_result) пишет только сервер — его не шлём.
        "ai": c.ai.as_ref().map(|a| json!({
            "prompt": a.prompt, "provider": a.provider, "id": a.id, "at": time::iso(a.at),
            "mode": crate::model::ai_mode(&a.mode),
        })),
        // Этап 8: null — «не сервер». Ещё раз по правилам сервера: одна неподходящая
        // ссылка не должна остановить всю отправку.
        "server": c.server.as_ref().map(ServerInfo::cleaned).map(|s| json!({
            "group": s.group, "hosting": s.hosting, "location": s.location, "ip": s.ip,
            "specs": s.specs, "panel": s.panel,
        })),
        // 0.10.0: закреплена ли запись — общее для всех устройств.
        "pinned": c.pinned,
    })
}

fn parse_server(o: &Value) -> Option<ServerInfo> {
    let s = o.get("server").filter(|s| s.is_object())?;
    let text = |key: &str| str_of(s, key).unwrap_or_default();
    Some(
        ServerInfo {
            group: text("group"),
            hosting: text("hosting"),
            location: text("location"),
            ip: text("ip"),
            specs: text("specs"),
            panel: text("panel"),
        }
        .cleaned(),
    )
}

fn parse_ai(o: &Value) -> Option<AiRequest> {
    let a = o.get("ai").filter(|a| a.is_object())?;
    AiRequest {
        prompt: str_of(a, "prompt")?,
        provider: str_of(a, "provider"),
        id: str_of(a, "id")?,
        at: moment(a, "at").ok().flatten()?,
        // Сервер до 0.8.1 режима не присылает — обычный.
        mode: str_of(a, "mode").unwrap_or_default(),
    }
    .cleaned()
}

fn parse_ai_result(o: &Value) -> Option<AiResult> {
    let r = o.get("ai_result").filter(|r| r.is_object())?;
    let answer = r.get("answer").filter(|a| a.is_object()).and_then(|a| {
        Some(AiAnswer {
            request_id: str_of(a, "request_id")?,
            prompt: str_of(a, "prompt").unwrap_or_default(),
            text: str_of(a, "text")?,
            provider: str_of(a, "provider").unwrap_or_default(),
            model: str_of(a, "model").unwrap_or_default(),
            finish: str_of(a, "finish").unwrap_or_else(|| "stop".into()),
            at: moment(a, "at").ok().flatten()?,
            tokens_in: a.get("tokens_in").and_then(Value::as_i64),
            tokens_out: a.get("tokens_out").and_then(Value::as_i64),
        })
    });
    Some(AiResult {
        request_id: str_of(r, "request_id")?,
        status: str_of(r, "status")?,
        error: str_of(r, "error"),
        provider: str_of(r, "provider"),
        updated_at: moment(r, "updated_at").ok().flatten()?,
        answer,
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

/// Поля этапов 4–7. У записи от сервера до этапа (и у баз, сохранённых тогда) их нет — пусто.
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
        ai: parse_ai(o),
        ai_result: parse_ai_result(o),
        server: parse_server(o),
        // Нет поля — сервер до 0.10.0: не закреплена.
        pinned: o.get("pinned").and_then(Value::as_bool).unwrap_or(false),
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
    fn pinned_goes_out_and_comes_back() {
        let item = Item { content: Content { pinned: true, ..Content::default() }, ..sample_item() };
        let v = item_json(&item);
        assert_eq!(v["pinned"], true);
        assert!(parse_content(&v).pinned);
        assert_eq!(item_json(&sample_item())["pinned"], false);
        // Сервер до 0.10.0 поля не присылает — не закреплена.
        assert!(!parse_content(&json!({"title": "x"})).pinned);
    }

    #[test]
    fn server_goes_out_and_comes_back() {
        let node = ServerInfo {
            group: "ВПН".into(),
            hosting: "Hostoff".into(),
            location: "Нидерланды".into(),
            ip: "203.0.113.10".into(),
            specs: "2 CPU / 4 RAM / 60 SSD".into(),
            panel: "https://my.hostoff.example/servers/42".into(),
        };
        let item = Item { content: Content { server: Some(node.clone()), ..Content::default() }, ..sample_item() };
        let v = item_json(&item);
        assert_eq!(v["server"]["ip"], "203.0.113.10");
        assert_eq!(v["server"]["panel"], "https://my.hostoff.example/servers/42");
        assert_eq!(parse_content(&v).server, Some(node));
        // Не сервер — null; сервер с пустыми полями — всё равно сервер.
        assert!(item_json(&sample_item())["server"].is_null());
        let empty = Item { content: Content { server: Some(ServerInfo::default()), ..Content::default() }, ..sample_item() };
        assert_eq!(item_json(&empty)["server"]["group"], "");
        assert_eq!(parse_content(&json!({"server": {}})).server, Some(ServerInfo::default()));
        assert!(parse_content(&json!({"title": "x"})).server.is_none());
    }

    #[test]
    fn server_link_and_lines_are_cleaned() {
        let odd = ServerInfo {
            ip: "  203.0.113.10\n 2001:db8::1 ".into(),
            group: "x".repeat(70),
            panel: "javascript:alert(1)".into(),
            ..ServerInfo::default()
        };
        let item = Item { content: Content { server: Some(odd), ..Content::default() }, ..sample_item() };
        let v = item_json(&item);
        assert_eq!(v["server"]["ip"], "203.0.113.10 2001:db8::1");
        assert_eq!(v["server"]["group"].as_str().unwrap().chars().count(), 60);
        assert_eq!(v["server"]["panel"], "");
        for bad in ["ftp://hoster.example", "https://a b.example", "https://панель.рф", "http://x"] {
            assert_eq!(crate::model::clean_link(bad), "", "{bad}");
        }
        assert_eq!(crate::model::clean_link(" HTTPS://Hoster.example/a?b=1 "), "HTTPS://Hoster.example/a?b=1");
    }

    #[test]
    fn ai_request_goes_out_and_answer_comes_back() {
        let request = AiRequest { prompt: "Подбери БП".into(), provider: Some("home".into()), id: "r1".into(),
                                  at: time::parse_iso("2026-12-21T09:30:00Z").unwrap(), mode: "standard".into() };
        let mut item = Item { content: Content { ai: Some(request.clone()), ..Content::default() }, ..sample_item() };
        item.content.ai_result = Some(AiResult {
            request_id: "r1".into(), status: "done".into(), error: None, provider: None, updated_at: 0, answer: None,
        });
        let v = item_json(&item);
        assert_eq!(v["ai"], json!({"prompt": "Подбери БП", "provider": "home", "id": "r1",
                                   "at": "2026-12-21T09:30:00.000Z", "mode": "standard"}));
        assert!(v.get("ai_result").is_none(), "ответ пишет только сервер — его не шлём");
        assert_eq!(parse_content(&v).ai, Some(request.clone()));
        assert!(item_json(&sample_item())["ai"].is_null());

        // Глубокий анализ (0.8.1) уходит и возвращается; у сервера до 0.8.1 режима нет — обычный.
        let deep = AiRequest { mode: "deep".into(), ..request.clone() };
        let v = item_json(&Item { content: Content { ai: Some(deep.clone()), ..Content::default() }, ..sample_item() });
        assert_eq!(v["ai"]["mode"], "deep");
        assert_eq!(parse_content(&v).ai, Some(deep));
        let old = json!({"ai": {"prompt": "Подбери БП", "provider": "home", "id": "r1", "at": "2026-12-21T09:30:00Z"}});
        assert_eq!(parse_content(&old).ai.unwrap().mode, "standard");
        let odd = json!({"ai": {"prompt": "x", "id": "r2", "at": "2026-12-21T09:30:00Z", "mode": "turbo"}});
        assert_eq!(parse_content(&odd).ai.unwrap().mode, "standard");

        let server = json!({
            "ai": {"prompt": "Подбери БП", "provider": null, "id": "r1", "at": "2026-12-21T09:30:00Z"},
            "ai_result": {"request_id": "r1", "status": "done", "error": null, "provider": "home",
                          "updated_at": "2026-12-21T09:31:00Z",
                          "answer": {"request_id": "r1", "prompt": "Подбери БП", "text": "## План", "provider": "home",
                                     "model": "qwen4-notes", "finish": "length", "at": "2026-12-21T09:31:00Z",
                                     "tokens_in": 120, "tokens_out": null}}
        });
        let content = parse_content(&server);
        assert_eq!(content.ai.unwrap().provider, None);
        let result = content.ai_result.unwrap();
        assert_eq!((result.status.as_str(), result.provider.as_deref()), ("done", Some("home")));
        let answer = result.answer.unwrap();
        assert_eq!((answer.text.as_str(), answer.finish.as_str(), answer.tokens_in, answer.tokens_out),
                   ("## План", "length", Some(120), None));
        // Пустой запрос и неизвестная модель: запроса нет и модель по умолчанию.
        assert!(parse_content(&json!({"ai": {"prompt": "  ", "id": "x", "at": "2026-12-21T09:30:00Z"}})).ai.is_none());
        let odd = parse_content(&json!({"ai": {"prompt": "а", "provider": "gpt-x", "id": "x", "at": "2026-12-21T09:30:00Z"}}));
        assert_eq!(odd.ai.unwrap().provider, None);
    }

    #[test]
    fn ai_settings_from_the_server() {
        let state = parse_ai_state(&json!({
            "enabled": true, "default_provider": "claude", "per_hour": 30,
            "providers": [{"id": "home", "kind": "openai", "title": "Домашний Qwen", "base_url": "https://ai.example.com/v1",
                           "model": "qwen4-notes", "key_set": true, "ready": true, "custom": true}],
        }));
        assert!(state.enabled);
        assert_eq!(state.default_provider, "claude");
        assert_eq!(state.providers[0].title, "Домашний Qwen");
        assert!(state.providers[0].key_set && state.providers[0].custom);
        assert!(!parse_ai_state(&json!({"enabled": false})).enabled);
        // Чего не меняли — того нет в запросе; пустой ключ — «убрать».
        let change = AiProviderChange { model: Some("deepseek-flash".into()), key: Some(String::new()), ..Default::default() };
        assert_eq!(ai_provider_json(&change), json!({"model": "deepseek-flash", "key": ""}));
        let test = parse_ai_test(&json!({"ok": false, "error": "ключ не подошёл"}));
        assert!(!test.ok && test.error.as_deref() == Some("ключ не подошёл"));
        let tg = parse_telegram_state(&json!({"settings": {"ai": false}}));
        assert!(!tg.settings.ai && tg.settings.payments);
        assert_eq!(telegram_settings_json(&tg.settings)["ai"], false);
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

    #[test]
    fn release_from_the_update_channel() {
        // Образец ответа GET /api/v1/updates/windows (server/fmn/releases.py: describe).
        let reply = json!({
            "platform": "windows", "version": "0.9.1", "build": 512, "size": 7340032,
            "sha256": "ab".repeat(32), "notes": "0.9.1: правки", "pub_date": "2026-12-23T10:00:00Z",
            "url": "https://forgetmenot.example.com/api/v1/updates/windows/512", "signature": "c2ln"
        });
        let release = parse_release(&reply).unwrap();
        assert_eq!((release.version.as_str(), release.build, release.size), ("0.9.1", 512, 7340032));
        assert_eq!(release.notes, "0.9.1: правки");
        assert_eq!(release.published_at, time::parse_iso("2026-12-23T10:00:00Z"));
        // Без версии из трёх чисел, без сборки или адреса — не выпуск.
        for broken in [json!({"version": "0.9", "build": 1, "url": "https://x"}),
                       json!({"version": "0.9.1", "url": "https://x"}),
                       json!({"version": "0.9.1", "build": 1}),
                       json!({"version": "0.9.1", "build": 1, "url": "file:///C:/evil.exe"})] {
            assert!(parse_release(&broken).is_none(), "{broken}");
        }
    }

    #[test]
    fn newer_version_compares_numbers_not_text() {
        assert!(newer_version("0.9.0", "0.9.1"));
        assert!(newer_version("0.9.9", "0.10.0"));
        assert!(newer_version("0.9.1", "1.0.0"));
        assert!(!newer_version("0.9.1", "0.9.1"));
        assert!(!newer_version("0.10.0", "0.9.9"));
        assert!(!newer_version("0.9.0", "0.9"));
        assert!(!newer_version("0.9.0", "0.9.1-beta"));
        assert!(!newer_version("0.9.0", "0.9.1.2"));
    }
}
