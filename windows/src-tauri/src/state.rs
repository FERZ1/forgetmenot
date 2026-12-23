//! Общее состояние приложения и то, что уходит на экран.

use std::path::PathBuf;
use std::sync::atomic::{AtomicBool, AtomicI64, Ordering};
use std::sync::{Arc, Mutex};

use fmn_core::model::{Category, Item};
use fmn_core::protocol;
use fmn_core::settings::Settings;
use fmn_core::sync::SyncStatus;
use fmn_core::time::now_ms;
use fmn_core::Core;
use serde::Serialize;
use tokio::sync::Notify;

use crate::ring::Ringer;
use crate::update::{self, UpdateDto, Updates};

pub struct AppState {
    pub core: Arc<Core>,
    pub ringer: Arc<Ringer>,
    /// Обновление по кнопке (0.9.0).
    pub updates: Arc<Updates>,
    pub panel: Arc<PanelState>,
    /// Разбудить проверку будильников: поменялись записи или тихие часы.
    pub alarms_wake: Arc<Notify>,
    /// Экран пора обновить.
    pub ui_dirty: Arc<Notify>,
    /// Язык, который выбрал экран («ru» или «en»), — для меню в трее.
    pub ui_lang: Mutex<String>,
    /// Файлы, брошенные мышью в окно: экран решает, к какой записи их прикрепить,
    /// но путей не видит — прикрепляет команда, которая берёт их отсюда.
    pub dropped: Mutex<Vec<PathBuf>>,
}

impl AppState {
    pub fn refresh_ui(&self) {
        self.ui_dirty.notify_one();
    }
}

/// Состояние выдвижной панели.
#[derive(Default)]
pub struct PanelState {
    pub visible: AtomicBool,
    /// Закреплена: не прячется, когда уходит фокус.
    pub pinned: AtomicBool,
    /// Открыто системное окно выбора файла — панель не прячется, пока человек выбирает.
    pub dialog: AtomicBool,
    pub shown_at: AtomicI64,
    pub hidden_at: AtomicI64,
    /// Открыта подведённой к краю мышью и ещё не тронута — спрячется, когда мышь уйдёт.
    pub by_edge: AtomicBool,
    pub touched: AtomicBool,
    /// Когда панель в последний раз просила свежие данные с сервера.
    pub synced_at: AtomicI64,
}

impl PanelState {
    pub fn is_visible(&self) -> bool {
        self.visible.load(Ordering::SeqCst)
    }

    pub fn mark_shown(&self, by_edge: bool) {
        self.visible.store(true, Ordering::SeqCst);
        self.shown_at.store(now_ms(), Ordering::SeqCst);
        self.by_edge.store(by_edge, Ordering::SeqCst);
        self.touched.store(false, Ordering::SeqCst);
    }

    pub fn mark_hidden(&self) {
        self.visible.store(false, Ordering::SeqCst);
        self.hidden_at.store(now_ms(), Ordering::SeqCst);
        self.by_edge.store(false, Ordering::SeqCst);
    }

    pub fn since_shown(&self) -> i64 {
        now_ms() - self.shown_at.load(Ordering::SeqCst)
    }

    pub fn since_hidden(&self) -> i64 {
        now_ms() - self.hidden_at.load(Ordering::SeqCst)
    }

    /// Пора ли подтянуть свежее с сервера при открытии: не чаще раза в 20 секунд,
    /// чтобы мышь, задевающая край экрана, не дёргала сервер.
    pub fn take_sync_turn(&self) -> bool {
        let now = now_ms();
        let last = self.synced_at.load(Ordering::SeqCst);
        now - last >= 20_000 && self.synced_at.compare_exchange(last, now, Ordering::SeqCst, Ordering::SeqCst).is_ok()
    }
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
pub struct AccountDto {
    pub server: String,
    pub login: String,
    pub device_name: String,
    pub device_id: String,
}

/// Версия записи с сервера — для выбора при конфликте.
#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
pub struct ServerVersion {
    pub item: Item,
    pub updated_by: Option<String>,
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
pub struct ConflictDto {
    pub id: String,
    /// Пусто — запись удалили навсегда на другом устройстве.
    pub server: Option<ServerVersion>,
    pub detail: Option<String>,
}

/// Всё, что нужно экрану, одним куском.
#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
pub struct Snapshot {
    pub items: Vec<Item>,
    pub settings: Settings,
    pub account: Option<AccountDto>,
    /// Стартовый экран «Вход / Регистрация / Пока без сервера» (0.5.1).
    pub show_welcome: bool,
    pub last_server: String,
    pub last_login: String,
    pub default_device_name: String,
    pub sync: SyncStatus,
    pub conflicts: Vec<ConflictDto>,
    pub unsent: i64,
    pub version: String,
    /// Номер сборки из GitHub Actions; у своей сборки — нет.
    pub build: Option<String>,
    /// Есть ли версия новее и что с её установкой (0.9.0).
    pub update: UpdateDto,
    pub pinned: bool,
    pub autostart_active: bool,
    pub categories: Vec<Category>,
    pub files: FilesDto,
    /// Сервер не принял файл: «quota» — кончилось место пользователя, «disk» — диск сервера.
    pub storage_problem: Option<String>,
}

/// Что с файлами вложений на этом компьютере.
#[derive(Serialize, Default)]
#[serde(rename_all = "camelCase")]
pub struct FilesDto {
    /// Копия есть здесь — открывается сразу.
    pub local: Vec<String>,
    /// Добавлены здесь и ждут загрузки на сервер.
    pub pending: Vec<String>,
}

pub fn snapshot(state: &AppState, autostart_active: bool) -> Snapshot {
    let core = &state.core;
    let conflicts = core
        .sync
        .conflicts()
        .into_iter()
        .map(|c| ConflictDto {
            id: c.id,
            server: c.server_json.as_deref().and_then(|json| protocol::parse_item_text(json).ok()).map(|s| ServerVersion {
                item: s.to_item(None),
                updated_by: s.updated_by,
            }),
            detail: c.detail,
        })
        .collect();
    let items = core.repo.items().unwrap_or_default();
    let mut files = FilesDto::default();
    for item in &items {
        for attachment in &item.content.attachments {
            if core.repo.local_file(&attachment.id).is_some() {
                files.local.push(attachment.id.clone());
            }
        }
    }
    files.pending = core.store.pending_uploads().unwrap_or_default().into_iter().map(|(id, _)| id).collect();
    Snapshot {
        items,
        settings: core.settings.get(),
        account: core.account.current().map(|s| AccountDto {
            server: s.state.server,
            login: s.state.login,
            device_name: s.state.device_name,
            device_id: s.state.device_id,
        }),
        show_welcome: core.account.show_welcome(),
        last_server: core.account.last_server(),
        last_login: core.account.last_login(),
        default_device_name: default_device_name(),
        sync: core.sync.status(),
        conflicts,
        unsent: core.unsent(),
        version: env!("CARGO_PKG_VERSION").to_string(),
        build: update::BUILD.map(str::to_string),
        update: state.updates.get(),
        pinned: state.panel.pinned.load(Ordering::SeqCst),
        autostart_active,
        categories: core.repo.categories().unwrap_or_default(),
        files,
        storage_problem: core.sync.storage_problem(),
    }
}

/// Имя компьютера — так он будет подписан в списке устройств.
pub fn default_device_name() -> String {
    std::env::var("COMPUTERNAME")
        .or_else(|_| std::env::var("HOSTNAME"))
        .map(|n| n.trim().to_string())
        .ok()
        .filter(|n| !n.is_empty())
        .unwrap_or_else(|| "Windows".to_string())
}
