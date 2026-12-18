//! Предметная модель — та же, что на телефоне (android/.../domain/Model.kt)
//! и на сервере. Заметка и задача — одна сущность: пустой срок означает заметку.

use serde::{Deserialize, Serialize};

pub const MAX_TITLE: usize = 500;
pub const MAX_BODY: usize = 100_000;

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
}

impl Item {
    pub fn is_note(&self) -> bool {
        self.deadline_at.is_none()
    }

    pub fn in_trash(&self) -> bool {
        self.deleted_at.is_some()
    }

    pub fn is_open(&self) -> bool {
        self.deleted_at.is_none() && self.status.is_open()
    }
}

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
