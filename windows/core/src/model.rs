//! Предметная модель — та же, что на телефоне (android/.../domain/Model.kt)
//! и на сервере. Заметка и задача — одна сущность: пустой срок означает заметку.

use serde::{Deserialize, Serialize};

use crate::repeat::{self, HistoryEntry, Repeat};

pub const MAX_TITLE: usize = 500;
pub const MAX_BODY: usize = 100_000;
// Те же пороги, что на сервере (server/fmn/schemas.py).
pub const MAX_TAG: usize = 64;
pub const MAX_TAGS: usize = 20;
pub const MAX_ITEM_CATEGORIES: usize = 20;
pub const MAX_CATEGORY_NAME: usize = 60;
pub const MAX_CHECKLIST: usize = 200;
pub const MAX_CHECKLIST_TEXT: usize = 500;
pub const MAX_ATTACHMENTS: usize = 20;
pub const MAX_FILENAME: usize = 255;
pub const MAX_ATTACHMENT_BYTES: u64 = 25 * 1024 * 1024;
/// Потолок суммы — 100 миллионов; хранится в копейках (центах), как на сервере.
pub const MAX_AMOUNT: i64 = 10_000_000_000;
/// Валюты и статьи расходов (этап 6) — те же, что у сервера и платёжного бота.
pub const CURRENCIES: [&str; 3] = ["RUB", "USD", "EUR"];
pub const SPEND_CATEGORIES: [&str; 7] = ["sub", "server", "domain", "telecom", "service", "home", "other"];
/// Провайдеры ИИ (этап 7): свой сервер и четыре облака — как на сервере.
pub const AI_PROVIDERS: [&str; 5] = ["home", "deepseek", "glm", "gemini", "claude"];
pub const MAX_AI_PROMPT: usize = 20_000;
/// Запись-сервер (этап 8): пороги — как у сервера (schemas.ServerInfo).
pub const MAX_SERVER_NAME: usize = 60;
pub const MAX_SERVER_LINE: usize = 300;
pub const MAX_SERVER_LINK: usize = 500;

/// Значения совпадают с полем status на сервере.
#[derive(Clone, Copy, Debug, PartialEq, Eq, Hash, Serialize, Deserialize)]
#[serde(rename_all = "lowercase")]
pub enum Status {
    Planned,
    Active,
    Done,
    Cancelled,
}

impl Status {
    pub fn wire(self) -> &'static str {
        match self {
            Status::Planned => "planned",
            Status::Active => "active",
            Status::Done => "done",
            Status::Cancelled => "cancelled",
        }
    }

    pub fn from_wire(value: &str) -> Status {
        match value {
            "active" => Status::Active,
            "done" => Status::Done,
            "cancelled" => Status::Cancelled,
            _ => Status::Planned,
        }
    }

    pub fn is_open(self) -> bool {
        matches!(self, Status::Planned | Status::Active)
    }
}

/// Значения совпадают с полем priority на сервере.
#[derive(Clone, Copy, Debug, PartialEq, Eq, Hash, Serialize, Deserialize)]
#[serde(rename_all = "lowercase")]
pub enum Priority {
    Low,
    Normal,
    High,
    Critical,
}

impl Priority {
    pub fn wire(self) -> &'static str {
        match self {
            Priority::Low => "low",
            Priority::Normal => "normal",
            Priority::High => "high",
            Priority::Critical => "critical",
        }
    }

    pub fn from_wire(value: &str) -> Priority {
        match value {
            "low" => Priority::Low,
            "high" => Priority::High,
            "critical" => Priority::Critical,
            _ => Priority::Normal,
        }
    }
}

/// Запись. Время — миллисекунды UTC.
///
/// `snooze_at` живёт только на этом устройстве: повтор звонка после
/// «отложить 10/30/60 минут», сам срок при этом не меняется.
#[derive(Clone, Debug, PartialEq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct Item {
    pub id: String,
    pub title: String,
    #[serde(default)]
    pub body: String,
    pub deadline_at: Option<i64>,
    pub status: Status,
    pub priority: Priority,
    #[serde(default)]
    pub reminders: Vec<i32>,
    pub created_at: i64,
    pub updated_at: i64,
    pub completed_at: Option<i64>,
    pub deleted_at: Option<i64>,
    pub snooze_at: Option<i64>,
    /// Категории, теги, чек-лист и вложения — в JSON те же поля, что у записи.
    #[serde(flatten)]
    pub content: Content,
}

impl Item {
    pub fn is_note(&self) -> bool {
        self.deadline_at.is_none()
    }

    /// Запись с суммой: открытая — платёж, выполненная — трата.
    pub fn has_money(&self) -> bool {
        self.content.money.is_some()
    }

    pub fn in_trash(&self) -> bool {
        self.deleted_at.is_some()
    }

    pub fn is_open(&self) -> bool {
        self.deleted_at.is_none() && self.status.is_open()
    }
}

/// Пункт чек-листа. Порядок — по `position`.
#[derive(Clone, Debug, Default, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct ChecklistEntry {
    pub id: String,
    pub text: String,
    #[serde(default)]
    pub done: bool,
    #[serde(default)]
    pub position: i32,
}

/// Описание вложения. Сам файл — отдельно: на сервере и в папке вложений здесь.
#[derive(Clone, Debug, Default, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct Attachment {
    pub id: String,
    pub name: String,
    pub mime: String,
    pub size: i64,
    pub sha256: String,
    pub created_at: i64,
    /// Загружено ли содержимое на сервер — со слов сервера.
    #[serde(default)]
    pub uploaded: bool,
}

/// Сумма записи (этап 6). Платёж — открытая запись с суммой и сроком, трата —
/// выполненная запись с суммой. `of` — у траты, записанной «Оплачено»: id платежа.
#[derive(Clone, Debug, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct Money {
    /// В копейках (центах).
    pub amount: i64,
    pub currency: String,
    pub category: String,
    #[serde(default)]
    pub of: Option<String>,
}

impl Money {
    /// Неизвестная валюта или статья — рубли и «Другое»; сумма вне пределов — суммы нет.
    pub fn cleaned(&self) -> Option<Money> {
        if !(1..=MAX_AMOUNT).contains(&self.amount) {
            return None;
        }
        Some(Money {
            amount: self.amount,
            currency: if CURRENCIES.contains(&self.currency.as_str()) { self.currency.clone() } else { "RUB".into() },
            category: if SPEND_CATEGORIES.contains(&self.category.as_str()) { self.category.clone() } else { "other".into() },
            of: self.of.clone().filter(|o| !o.is_empty()),
        })
    }
}

/// Как напоминать на устройствах (этап 6): звонком или тихо — окном без звука.
#[derive(Clone, Copy, Debug, Default, PartialEq, Eq, Hash, Serialize, Deserialize)]
#[serde(rename_all = "lowercase")]
pub enum Alert {
    #[default]
    Ring,
    Quiet,
}

impl Alert {
    pub fn wire(self) -> &'static str {
        match self {
            Alert::Ring => "ring",
            Alert::Quiet => "quiet",
        }
    }

    pub fn from_wire(value: &str) -> Alert {
        if value == "quiet" {
            Alert::Quiet
        } else {
            Alert::Ring
        }
    }
}

/// Запрос к ИИ из задачи (этап 7). Новый id — новый запрос: поменяли текст,
/// модель или режим, нажали «Спросить ещё раз». `provider` пустой — модель по умолчанию.
#[derive(Clone, Debug, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct AiRequest {
    pub prompt: String,
    #[serde(default)]
    pub provider: Option<String>,
    /// id и время даёт ядро, а не экран (repo::new_request), поэтому экран может их не слать.
    #[serde(default)]
    pub id: String,
    /// Когда задан, мс.
    #[serde(default)]
    pub at: i64,
    /// 0.8.1: «deep» — глубокий анализ своей нейросетью (с рассуждениями), иначе
    /// «standard». Облака режим не замечают.
    #[serde(default = "standard_mode")]
    pub mode: String,
}

pub const AI_MODE_STANDARD: &str = "standard";
pub const AI_MODE_DEEP: &str = "deep";

fn standard_mode() -> String {
    AI_MODE_STANDARD.into()
}

/// Режим одним из двух: всё, кроме «deep», — обычный.
pub fn ai_mode(raw: &str) -> String {
    if raw == AI_MODE_DEEP { AI_MODE_DEEP } else { AI_MODE_STANDARD }.into()
}

impl AiRequest {
    /// Пустой запрос — запроса нет; неизвестный провайдер — модель по умолчанию.
    pub fn cleaned(&self) -> Option<AiRequest> {
        let prompt = take_chars(self.prompt.trim(), MAX_AI_PROMPT);
        if prompt.is_empty() || self.id.is_empty() {
            return None;
        }
        Some(AiRequest {
            prompt,
            provider: self.provider.clone().filter(|p| AI_PROVIDERS.contains(&p.as_str())),
            id: self.id.clone(),
            at: self.at,
            mode: ai_mode(&self.mode),
        })
    }
}

/// Запись-сервер (этап 8): для чего он, у кого, где, адрес и характеристики.
/// Оплата сервера — обычные сумма, срок и повтор той же записи, название —
/// её заголовок. Пустые поля допустимы: сервер — уже то, что поле есть.
#[derive(Clone, Debug, Default, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase", default)]
pub struct ServerInfo {
    /// Для чего: «ВПН», «Боты».
    pub group: String,
    pub hosting: String,
    pub location: String,
    pub ip: String,
    /// Характеристики одной строкой: «2 CPU / 4 RAM / 60 SSD».
    pub specs: String,
    /// Ссылка на панель хостинга — только http(s).
    pub panel: String,
}

impl ServerInfo {
    pub fn cleaned(&self) -> ServerInfo {
        ServerInfo {
            group: clean_line(&self.group, MAX_SERVER_NAME),
            hosting: clean_line(&self.hosting, MAX_SERVER_NAME),
            location: clean_line(&self.location, MAX_SERVER_NAME),
            ip: clean_line(&self.ip, MAX_SERVER_LINE),
            specs: clean_line(&self.specs, MAX_SERVER_LINE),
            panel: clean_link(&self.panel),
        }
    }
}

/// Ссылка на панель хостинга: http(s) из видимых знаков ASCII; иначе — пусто.
/// Строже сервера: он отверг бы всю отправку из-за одной неподходящей ссылки.
pub fn clean_link(link: &str) -> String {
    let l = link.trim();
    let lower = l.to_ascii_lowercase();
    let web = lower.starts_with("https://") || lower.starts_with("http://");
    if !web || l.len() < 10 || l.len() > MAX_SERVER_LINK || !l.chars().all(|c| c.is_ascii_graphic()) {
        return String::new();
    }
    l.to_string()
}

/// Последний полученный ответ — вместе с запросом, на который он отвечал.
#[derive(Clone, Debug, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct AiAnswer {
    pub request_id: String,
    pub prompt: String,
    pub text: String,
    pub provider: String,
    pub model: String,
    /// «stop» — ответ целиком, «length» — обрезан пределом модели.
    pub finish: String,
    pub at: i64,
    #[serde(default)]
    pub tokens_in: Option<i64>,
    #[serde(default)]
    pub tokens_out: Option<i64>,
}

/// Что сервер сделал с запросом: queued, running, waiting, done, failed. Пишет
/// только сервер; устройство хранит и показывает, но не отправляет.
#[derive(Clone, Debug, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct AiResult {
    pub request_id: String,
    pub status: String,
    #[serde(default)]
    pub error: Option<String>,
    #[serde(default)]
    pub provider: Option<String>,
    pub updated_at: i64,
    #[serde(default)]
    pub answer: Option<AiAnswer>,
}

/// Содержимое записи: категории, теги, чек-лист и вложения (этап 4), повтор и
/// история его разов (этап 5), сумма и способ напоминания (этап 6), запрос к ИИ
/// и ответ на него (этап 7).
#[derive(Clone, Debug, Default, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct Content {
    #[serde(default)]
    pub category_ids: Vec<String>,
    #[serde(default)]
    pub tags: Vec<String>,
    #[serde(default)]
    pub checklist: Vec<ChecklistEntry>,
    #[serde(default)]
    pub attachments: Vec<Attachment>,
    #[serde(default)]
    pub repeat: Option<Repeat>,
    #[serde(default)]
    pub history: Vec<HistoryEntry>,
    #[serde(default)]
    pub money: Option<Money>,
    #[serde(default)]
    pub alert: Alert,
    #[serde(default)]
    pub ai: Option<AiRequest>,
    #[serde(default)]
    pub ai_result: Option<AiResult>,
    #[serde(default)]
    pub server: Option<ServerInfo>,
    /// Закреплена наверху списков (0.10.0) — на всех устройствах: поле записи.
    #[serde(default)]
    pub pinned: bool,
}

/// Строка без управляющих символов и лишних пробелов.
pub fn clean_line(text: &str, limit: usize) -> String {
    let printable: String = text.chars().map(|c| if c.is_control() { ' ' } else { c }).collect();
    take_chars(&printable.split_whitespace().collect::<Vec<_>>().join(" "), limit)
}

impl Content {
    /// Привести к тем же правилам, что у сервера: теги без повторов без учёта
    /// регистра, пункты чек-листа по порядку с местами подряд с нуля.
    pub fn cleaned(&self) -> Content {
        let mut seen_categories = std::collections::HashSet::new();
        let category_ids = self
            .category_ids
            .iter()
            .filter(|c| !c.is_empty() && seen_categories.insert(c.to_string()))
            .take(MAX_ITEM_CATEGORIES)
            .cloned()
            .collect();

        let mut seen_tags = std::collections::HashSet::new();
        let tags = self
            .tags
            .iter()
            .map(|t| clean_line(t, MAX_TAG))
            .filter(|t| !t.is_empty() && seen_tags.insert(t.to_lowercase()))
            .take(MAX_TAGS)
            .collect();

        let mut checklist: Vec<ChecklistEntry> = self
            .checklist
            .iter()
            .map(|e| ChecklistEntry { text: clean_line(&e.text, MAX_CHECKLIST_TEXT), ..e.clone() })
            .filter(|e| !e.text.is_empty() && !e.id.is_empty())
            .collect();
        checklist.sort_by(|a, b| a.position.cmp(&b.position).then_with(|| a.id.cmp(&b.id)));
        let mut seen_entries = std::collections::HashSet::new();
        checklist.retain(|e| seen_entries.insert(e.id.clone()));
        checklist.truncate(MAX_CHECKLIST);
        for (index, entry) in checklist.iter_mut().enumerate() {
            entry.position = index as i32;
        }

        let mut seen_files = std::collections::HashSet::new();
        let mut attachments: Vec<Attachment> =
            self.attachments.iter().filter(|a| seen_files.insert(a.id.clone())).cloned().collect();
        attachments.truncate(MAX_ATTACHMENTS);

        Content {
            category_ids,
            tags,
            checklist,
            attachments,
            repeat: self.repeat.as_ref().map(Repeat::cleaned),
            history: repeat::clean_history(&self.history),
            money: self.money.as_ref().and_then(Money::cleaned),
            alert: self.alert,
            ai: self.ai.as_ref().and_then(AiRequest::cleaned),
            ai_result: self.ai_result.clone(),
            server: self.server.as_ref().map(ServerInfo::cleaned),
            pinned: self.pinned,
        }
    }

    /// «чек-лист 1/3» в строке списка.
    pub fn checklist_progress(&self) -> (usize, usize) {
        (self.checklist.iter().filter(|e| e.done).count(), self.checklist.len())
    }
}

/// Категория: верхний уровень, с цветом. Одна запись может быть в нескольких.
#[derive(Clone, Debug, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct Category {
    pub id: String,
    pub name: String,
    pub color: String,
    pub position: i32,
}

/// Цвет категории — «#RRGGBB»; всё остальное заменяется цветом по умолчанию.
pub fn clean_color(color: &str) -> String {
    let c = color.trim();
    if c.len() == 7 && c.starts_with('#') && c[1..].chars().all(|ch| ch.is_ascii_hexdigit()) {
        c.to_uppercase()
    } else {
        DEFAULT_CATEGORY_COLOR.to_string()
    }
}

pub const DEFAULT_CATEGORY_COLOR: &str = "#2F5FC4";

/// Запись как она лежит в базе: с ревизией сервера и отметкой «изменено здесь».
#[derive(Clone, Debug, PartialEq)]
pub struct ItemRow {
    pub item: Item,
    pub rev: i64,
    pub dirty: bool,
}

/// Обрезка по символам, а не по байтам: заголовок по-русски не должен рваться посреди буквы.
pub fn take_chars(text: &str, limit: usize) -> String {
    text.chars().take(limit).collect()
}
