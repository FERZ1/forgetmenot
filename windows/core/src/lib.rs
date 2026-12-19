//! Ядро forgetmenot для компьютера: записи, расписание звонков и синхронизация
//! с сервером. Без окон и системных вызовов — поэтому проверяется обычными
//! тестами на любой машине, а оболочка (src-tauri) только показывает и звонит.

pub mod account;
pub mod alarms;
pub mod api;
pub mod files;
pub mod model;
pub mod protocol;
pub mod reminders;
pub mod repeat;
pub mod repo;
pub mod settings;
pub mod store;
pub mod sync;
pub mod time;

use std::path::{Path, PathBuf};
use std::sync::Arc;

use tokio::runtime::Handle;
use tokio::sync::broadcast;

/// Что поменялось — для экрана, будильников и синхронизации.
#[derive(Clone, Debug, PartialEq)]
pub enum CoreEvent {
    /// Записи. `local` — правка человека здесь, её нужно отправить на сервер.
    Items { ids: Vec<String>, local: bool },
    /// Настройки (в том числе тихие часы, пришедшие с сервера).
    Settings,
    /// Состояние связи, конфликты, неотправленное.
    Sync,
}

pub struct Core {
    pub store: Arc<store::Store>,
    pub repo: Arc<repo::Repo>,
    pub settings: Arc<settings::SettingsStore>,
    pub account: Arc<account::Account>,
    pub sync: Arc<sync::SyncEngine>,
    pub alarms: alarms::Alarms,
    pub events: broadcast::Sender<CoreEvent>,
}

impl Core {
    /// База и папка файлов вложений.
    pub fn open(path: &Path, attachments: PathBuf, tokens: Arc<dyn account::TokenStore>, runtime: Handle) -> store::Result<Core> {
        let core = Self::with_store(Arc::new(store::Store::open(path)?), attachments, tokens, runtime);
        // Файлы записей, вычищенных из корзины, пока программа не работала.
        if let Err(e) = core.repo.cleanup_files() {
            log::warn!("уборка файлов вложений не удалась: {e}");
        }
        Ok(core)
    }

    pub fn with_store(
        store: Arc<store::Store>,
        attachments: PathBuf,
        tokens: Arc<dyn account::TokenStore>,
        runtime: Handle,
    ) -> Core {
        let (events, _) = broadcast::channel(256);
        let files = Arc::new(files::Files::new(attachments));
        let repo = Arc::new(repo::Repo::new(store.clone(), events.clone(), files));
        let settings = Arc::new(settings::SettingsStore::new(store.clone()));
        let account = Arc::new(account::Account::new(store.clone(), tokens));
        let sync = sync::SyncEngine::new(store.clone(), repo.clone(), account.clone(), settings.clone(), runtime, events.clone());
        let alarms = alarms::Alarms::new(store.clone());
        Core { store, repo, settings, account, sync, alarms, events }
    }

    /// Сколько правок ждут отправки: изменённые записи и удаления навсегда.
    pub fn unsent(&self) -> i64 {
        self.repo.unsent_count().unwrap_or(0)
    }
}
