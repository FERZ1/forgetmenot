//! Синхронизация с сервером — повтор SyncEngine телефона.
//!
//! Один обмен — один запрос: отправить свои правки (с базой — версией,
//! которую устройство видело от сервера последней), удаления навсегда и
//! реакции на звонки, принять изменения с прошлого раза. Сливает правки
//! сервер (server/fmn/sync.py); здесь только применяются его ответы.

use std::collections::{HashMap, HashSet};
use std::sync::{Arc, Mutex};
use std::time::Duration;

use serde::Serialize;
use serde_json::{json, Value};
use tokio::runtime::Handle;
use tokio::sync::{broadcast, watch};

use crate::account::{self, Account, AccountState, Session};
use crate::api::{Api, ApiError};
use crate::files;
use crate::model::{Category, Content, Item, ItemRow};
use crate::protocol::{self, CategoryResultEntry, ServerItem, SyncResultEntry};
use crate::reminders::QuietHours;
use crate::repo::Repo;
use crate::settings::SettingsStore;
use crate::store::{Ack, CategoryRow, Conflict, FileState, Store};
use crate::time::{self, now_ms};
use crate::CoreEvent;

/// Почему вложение не скачалось.
#[derive(Debug, thiserror::Error)]
pub enum FetchError {
    #[error("нет такого вложения")]
    Unknown,
    #[error("компьютер не подключён к серверу")]
    NotSignedIn,
    #[error("файл ещё не загружен с другого устройства")]
    NotUploaded,
    #[error("нет связи с сервером")]
    Offline,
    #[error("файл повреждён по дороге")]
    Damaged,
    #[error("{0}")]
    Other(String),
}

/// Что показывает индикатор связи.
#[derive(Clone, Debug, PartialEq, Serialize)]
#[serde(tag = "state", rename_all = "camelCase")]
pub enum SyncStatus {
    /// Сервер не подключён — компьютер работает сам по себе.
    Off,
    Running,
    /// На связи, всё отправлено.
    Ok { at: i64 },
    /// Нет связи. Обычный режим, а не ошибка: напоминания звонят, правки уедут позже.
    Offline { since: i64 },
    /// Устройство отключили или срок входа истёк. Единственное состояние, которое требует действия.
    NeedsLogin,
    Failed { message: String },
}

/// Почему не получилось войти.
#[derive(Clone, Copy, Debug, PartialEq, Eq, Serialize)]
#[serde(rename_all = "camelCase")]
pub enum LoginProblem {
    WrongPassword,
    TooManyAttempts,
    Busy,
    NoConnection,
    Server,
    /// Регистрация: такой логин уже есть.
    LoginTaken,
    /// Регистрация на сервере выключена (REGISTRATION_OPEN=0).
    RegistrationClosed,
    /// Сервер не принял логин или пароль по своим правилам.
    BadInput,
}

impl From<&ApiError> for LoginProblem {
    fn from(e: &ApiError) -> Self {
        match e {
            ApiError::Auth => LoginProblem::WrongPassword,
            ApiError::Server { code: 429, .. } => LoginProblem::TooManyAttempts,
            ApiError::Server { code: 503, .. } => LoginProblem::Busy,
            ApiError::Server { code: 409, .. } => LoginProblem::LoginTaken,
            ApiError::Server { code: 403, .. } => LoginProblem::RegistrationClosed,
            ApiError::Server { code: 422, .. } => LoginProblem::BadInput,
            ApiError::Offline(_) => LoginProblem::NoConnection,
            _ => LoginProblem::Server,
        }
    }
}

pub const DELETED_ELSEWHERE: &str = "deleted_elsewhere";
/// Ответ сервера на чужой id (server/fmn/api/sync.py, apply_change).
const ID_TAKEN: &str = "id занят";

const DEBOUNCE_MS: u64 = 1_500;
const MAX_ROUNDS: usize = 50;
const MAX_CHANGES: usize = 100;
const MAX_DELETIONS: usize = 200;
const MAX_ACKS: usize = 200;
const PULL_LIMIT: i64 = 200;
const MAX_REQUEST_BYTES: usize = 1_200_000;
const K_STORAGE_PROBLEM: &str = "storage_problem";

#[derive(Default)]
struct Requests {
    requested: bool,
    worker: bool,
}

/// Почему с лентой календаря не вышло — экран показывает это словами.
#[derive(Debug, Clone, Copy, PartialEq, Eq, thiserror::Error)]
pub enum FeedError {
    #[error("notSignedIn")]
    NotSignedIn,
    #[error("needsLogin")]
    NeedsLogin,
    #[error("offline")]
    Offline,
    #[error("unknown")]
    Unknown,
}

/// Почему не вышло с Telegram или переносом из бота (этап 6) — словами на экране.
/// `rejected:<причина>` — сервер объяснил, что не так (например, не тот файл).
#[derive(Debug, Clone, PartialEq, Eq, thiserror::Error)]
pub enum ServiceError {
    #[error("notSignedIn")]
    NotSignedIn,
    #[error("needsLogin")]
    NeedsLogin,
    #[error("offline")]
    Offline,
    #[error("notConfigured")]
    NotConfigured,
    #[error("rejected:{0}")]
    Rejected(String),
    #[error("unknown")]
    Unknown,
}

impl From<ApiError> for ServiceError {
    fn from(e: ApiError) -> Self {
        match e {
            ApiError::Auth => ServiceError::NeedsLogin,
            ApiError::Offline(_) => ServiceError::Offline,
            ApiError::Server { code: 409, .. } => ServiceError::NotConfigured,
            // 403 — например, ИИ на сервере не включён: сервер сам объясняет, что делать.
            ApiError::Server { code: 403 | 422, detail } => ServiceError::Rejected(detail.unwrap_or_default()),
            _ => ServiceError::Unknown,
        }
    }
}

impl From<FeedError> for ServiceError {
    fn from(e: FeedError) -> Self {
        match e {
            FeedError::NotSignedIn => ServiceError::NotSignedIn,
            FeedError::NeedsLogin => ServiceError::NeedsLogin,
            FeedError::Offline => ServiceError::Offline,
            FeedError::Unknown => ServiceError::Unknown,
        }
    }
}

impl From<ApiError> for FeedError {
    fn from(e: ApiError) -> Self {
        match e {
            ApiError::Auth => FeedError::NeedsLogin,
            ApiError::Offline(_) => FeedError::Offline,
            _ => FeedError::Unknown,
        }
    }
}

pub struct SyncEngine {
    store: Arc<Store>,
    repo: Arc<Repo>,
    account: Arc<Account>,
    settings: Arc<SettingsStore>,
    api: Api,
    runtime: Handle,
    events: broadcast::Sender<CoreEvent>,
    status: watch::Sender<SyncStatus>,
    lock: tokio::sync::Mutex<()>,
    requests: Mutex<Requests>,
}

impl SyncEngine {
    pub fn new(
        store: Arc<Store>,
        repo: Arc<Repo>,
        account: Arc<Account>,
        settings: Arc<SettingsStore>,
        runtime: Handle,
        events: broadcast::Sender<CoreEvent>,
    ) -> Arc<SyncEngine> {
        let initial = if account.current().is_none() {
            SyncStatus::Off
        } else if account.needs_login() {
            SyncStatus::NeedsLogin
        } else if account.last_sync_at() > 0 {
            SyncStatus::Ok { at: account.last_sync_at() }
        } else {
            SyncStatus::Running
        };
        let (status, _) = watch::channel(initial);
        Arc::new(SyncEngine {
            store,
            repo,
            account,
            settings,
            api: Api::new(),
            runtime,
            events,
            status,
            lock: tokio::sync::Mutex::new(()),
            requests: Mutex::new(Requests::default()),
        })
    }

    pub fn api(&self) -> &Api {
        &self.api
    }

    /// Последняя жалоба сервера на место для вложений (квота или диск), пусто — всё хорошо.
    pub fn storage_problem(&self) -> Option<String> {
        self.store.kv_get(K_STORAGE_PROBLEM).ok().flatten()
    }

    pub fn status(&self) -> SyncStatus {
        self.status.borrow().clone()
    }

    pub fn subscribe_status(&self) -> watch::Receiver<SyncStatus> {
        self.status.subscribe()
    }

    fn set_status(&self, status: SyncStatus) {
        if *self.status.borrow() != status {
            self.status.send_replace(status);
            let _ = self.events.send(CoreEvent::Sync);
        }
    }

    fn active(&self) -> bool {
        self.account.current().is_some() && !self.account.needs_login()
    }

    /// Попросить обмен. Серия просьб подряд сливается в один обмен; идущий обмен не прерывается.
    pub fn request_sync(self: &Arc<Self>, delay_ms: Option<u64>) {
        if !self.active() {
            return;
        }
        let delay = delay_ms.unwrap_or(DEBOUNCE_MS);
        let mut r = self.requests.lock().unwrap_or_else(|p| p.into_inner());
        r.requested = true;
        if r.worker {
            return;
        }
        r.worker = true;
        drop(r);
        let me = self.clone();
        self.runtime.spawn(async move {
            tokio::time::sleep(Duration::from_millis(delay)).await;
            while me.take_request() {
                me.sync_now().await;
            }
        });
    }

    fn take_request(&self) -> bool {
        let mut r = self.requests.lock().unwrap_or_else(|p| p.into_inner());
        if !r.requested {
            r.worker = false;
            return false;
        }
        r.requested = false;
        true
    }

    pub async fn sync_now(self: &Arc<Self>) -> SyncStatus {
        let result = {
            let _guard = self.lock.lock().await;
            match self.account.current() {
                None => SyncStatus::Off,
                Some(_) if self.account.needs_login() => SyncStatus::NeedsLogin,
                Some(session) => {
                    // «На связи» не мигает «синхронизацией» на каждой правке.
                    if !matches!(self.status(), SyncStatus::Ok { .. }) {
                        self.set_status(SyncStatus::Running);
                    }
                    self.attempt(&session).await
                }
            }
        };
        // Пока шёл обмен, могли выйти из учётной записи — тогда индикатор гаснет.
        let shown = if self.account.current().is_none() { SyncStatus::Off } else { result };
        self.set_status(shown.clone());
        shown
    }

    async fn attempt(&self, session: &Session) -> SyncStatus {
        match self.exchange(session).await {
            Ok(()) => {
                let now = now_ms();
                self.account.set_last_sync_at(now);
                SyncStatus::Ok { at: now }
            }
            Err(SyncError::Api(ApiError::Auth)) => {
                // Ключ устройства отозван или истёк: стучаться с ним дальше бессмысленно.
                self.account.set_needs_login(true);
                SyncStatus::NeedsLogin
            }
            Err(SyncError::Api(e @ ApiError::Offline(_))) => {
                log::info!("синхронизация: {e}");
                SyncStatus::Offline { since: now_ms() }
            }
            Err(e) => {
                log::warn!("синхронизация: {e}");
                SyncStatus::Failed { message: e.to_string() }
            }
        }
    }

    // ------------------------------------------------------------------ вход

    pub async fn sign_in(
        self: &Arc<Self>,
        server: &str,
        login: &str,
        password: &str,
        device_name: &str,
    ) -> Result<(), LoginProblem> {
        let reply = self.api.login(server, login, password, device_name).await.map_err(|e| LoginProblem::from(&e))?;
        self.signed_in(server, login, device_name, reply).await
    }

    /// Регистрация из приложения: новый пользователь на сервере и сразу вход
    /// с этого компьютера. Всё, что уже есть здесь, уезжает в новую учётную запись.
    pub async fn sign_up(
        self: &Arc<Self>,
        server: &str,
        login: &str,
        password: &str,
        device_name: &str,
    ) -> Result<(), LoginProblem> {
        let reply = self.api.register(server, login, password, device_name).await.map_err(|e| LoginProblem::from(&e))?;
        self.signed_in(server, login, device_name, reply).await
    }

    async fn signed_in(
        self: &Arc<Self>,
        server: &str,
        login: &str,
        device_name: &str,
        reply: crate::api::LoginResult,
    ) -> Result<(), LoginProblem> {
        let key = format!("{}|{}", server.to_lowercase(), login.to_lowercase());
        {
            let _guard = self.lock.lock().await;
            if self.account.bound_to().as_deref() != Some(key.as_str()) {
                self.start_over().map_err(|_| LoginProblem::Server)?;
            }
            self.account.set_bound_to(&key);
            let state = AccountState {
                server: server.to_string(),
                login: login.to_string(),
                device_name: device_name.to_string(),
                device_id: reply.device_id,
            };
            self.account.sign_in(state, &reply.token).map_err(|e| {
                log::error!("токен не сохранился: {e}");
                LoginProblem::Server
            })?;
        }
        self.set_status(SyncStatus::Running);
        self.sync_now().await;
        Ok(())
    }

    /// Первый вход или вход под другой учётной записью: прежние сверки с
    /// сервером не годятся. Всё, что есть на компьютере, уезжает как новое.
    fn start_over(&self) -> crate::store::Result<()> {
        self.account.set_cursor(None);
        self.account.set_instance_id(None);
        self.account.set_last_sync_at(0);
        // Свои тихие часы, если их здесь меняли, едут на сервер; нетронутые — берутся с сервера.
        self.account.set_settings_dirty(self.settings.get().quiet_hours() != QuietHours::default());
        self.store.clear_bases()?;
        self.store.clear_conflicts()?;
        self.store.clear_deletions()?;
        self.store.clear_acks()?;
        self.account.set_categories_tag(None);
        self.store.mark_all_categories_for_upload()?;
        self.repo.mark_all_for_upload()
    }

    /// Выход: задачи остаются и звонят как прежде, обмен прекращается.
    pub async fn sign_out(&self) {
        let Some(session) = self.account.current() else { return };
        let revoke = !self.account.needs_login();
        self.account.sign_out();
        self.set_status(SyncStatus::Off);
        // Ключ устройства отзывается и на сервере; без связи он просто истечёт сам.
        if revoke {
            let _ = self.api.logout(&session).await;
        }
    }

    pub async fn devices(&self) -> Option<Vec<protocol::RemoteDevice>> {
        let session = self.account.current()?;
        self.api.devices(&session).await.ok()
    }

    pub async fn revoke_device(&self, device_id: &str) -> bool {
        let Some(session) = self.account.current() else { return false };
        self.api.revoke_device(&session, device_id).await.is_ok()
    }

    // -------------------------------------------------------- лента календаря

    fn feed_session(&self) -> Result<Session, FeedError> {
        match self.account.current() {
            Some(_) if self.account.needs_login() => Err(FeedError::NeedsLogin),
            Some(session) => Ok(session),
            None => Err(FeedError::NotSignedIn),
        }
    }

    /// Включена ли лента календаря и когда её забирали.
    pub async fn feed_state(&self) -> Result<protocol::FeedState, FeedError> {
        let session = self.feed_session()?;
        self.api.feed_state(&session).await.map_err(FeedError::from)
    }

    /// Включить ленту или выдать новую ссылку взамен старой — ссылка видна только сейчас.
    pub async fn feed_create(&self) -> Result<String, FeedError> {
        let session = self.feed_session()?;
        self.api.feed_create(&session).await.map_err(FeedError::from)
    }

    pub async fn feed_delete(&self) -> Result<(), FeedError> {
        let session = self.feed_session()?;
        self.api.feed_delete(&session).await.map_err(FeedError::from)
    }

    // --------------------------------------------------------------- Telegram

    pub async fn telegram_state(&self) -> Result<protocol::TelegramState, ServiceError> {
        let session = self.feed_session()?;
        Ok(self.api.telegram_state(&session).await?)
    }

    pub async fn telegram_link(&self) -> Result<String, ServiceError> {
        let session = self.feed_session()?;
        Ok(self.api.telegram_link(&session).await?)
    }

    pub async fn telegram_unlink(&self) -> Result<(), ServiceError> {
        let session = self.feed_session()?;
        Ok(self.api.telegram_unlink(&session).await?)
    }

    pub async fn telegram_settings(&self, settings: &protocol::TelegramSettings) -> Result<protocol::TelegramState, ServiceError> {
        let session = self.feed_session()?;
        Ok(self.api.telegram_settings(&session, settings).await?)
    }

    // -------------------------------------------- обновление по кнопке (0.9.0)

    /// Что лежит на сервере для Windows. Сервер до 0.9.0 адреса не знает (404) —
    /// «не настроено»: обновления по кнопке там просто ещё нет.
    pub async fn latest_release(&self) -> Result<Option<protocol::ReleaseInfo>, ServiceError> {
        let session = self.feed_session()?;
        match self.api.latest_release(&session).await {
            Err(ApiError::Server { code: 404, .. }) => Err(ServiceError::NotConfigured),
            other => Ok(other?),
        }
    }

    // ---------------------------------------------------------------- ИИ (этап 7)

    pub async fn ai_state(&self) -> Result<protocol::AiState, ServiceError> {
        let session = self.feed_session()?;
        Ok(self.api.ai_state(&session).await?)
    }

    pub async fn ai_provider(
        &self,
        provider: &str,
        change: &protocol::AiProviderChange,
    ) -> Result<protocol::AiState, ServiceError> {
        let session = self.feed_session()?;
        Ok(self.api.ai_provider(&session, provider, change).await?)
    }

    pub async fn ai_default(&self, provider: &str) -> Result<protocol::AiState, ServiceError> {
        let session = self.feed_session()?;
        Ok(self.api.ai_default(&session, provider).await?)
    }

    pub async fn ai_test(&self, provider: &str) -> Result<protocol::AiTestResult, ServiceError> {
        let session = self.feed_session()?;
        Ok(self.api.ai_test(&session, provider).await?)
    }

    /// Перенос из платёжного бота; новые записи приезжают следующим обменом — он запускается сразу.
    pub async fn import_payments_bot(
        self: &Arc<Self>,
        payments_csv: &str,
        expenses_csv: &str,
    ) -> Result<protocol::ImportResult, ServiceError> {
        let session = self.feed_session()?;
        let result = self.api.import_payments_bot(&session, payments_csv, expenses_csv).await?;
        self.sync_now().await;
        Ok(result)
    }

    // -------------------------------------------------------------- конфликты

    /// Оставить версию этого компьютера: отправить её поверх серверной.
    pub fn keep_mine(self: &Arc<Self>, id: &str) -> crate::store::Result<()> {
        let Some(conflict) = self.store.conflict(id)? else { return Ok(()) };
        match conflict.server_json.as_deref().and_then(|j| protocol::parse_item_text(j).ok()) {
            // На другом устройстве её удалили навсегда — создать заново.
            None => {
                self.repo.set_rev(id, 0)?;
                self.store.delete_base(id)?;
            }
            // База = нынешняя версия сервера: сервер увидит, что её с тех пор не трогали, и возьмёт нашу целиком.
            Some(server) => {
                self.repo.set_rev(id, server.rev)?;
                self.store.put_base(id, &server.json)?;
            }
        }
        self.store.delete_conflict(id)?;
        let _ = self.events.send(CoreEvent::Sync);
        self.request_sync(Some(0));
        Ok(())
    }

    /// Взять версию сервера (или согласиться с удалением).
    pub fn take_server(&self, id: &str) -> crate::store::Result<()> {
        let Some(conflict) = self.store.conflict(id)? else { return Ok(()) };
        match conflict.server_json.as_deref().and_then(|j| protocol::parse_item_text(j).ok()) {
            None => {
                self.repo.delete_from_server(id)?;
                self.store.delete_base(id)?;
            }
            Some(server) => {
                let local = self.repo.get(id)?;
                self.repo.apply_from_server(&server.to_item(local.as_ref()), server.rev)?;
                self.store.put_base(id, &server.json)?;
            }
        }
        self.store.delete_conflict(id)?;
        let _ = self.events.send(CoreEvent::Sync);
        Ok(())
    }

    // ---------------------------------------------------------- реакции на звонок

    pub fn record_ack(self: &Arc<Self>, item_id: &str, fire_at: i64, offset_min: i32, action: &str, snooze_until: Option<i64>) {
        if !self.active() {
            return;
        }
        let ack = Ack {
            seq: 0,
            item_id: item_id.to_string(),
            fire_at,
            offset_min,
            action: action.to_string(),
            snooze_until,
            acted_at: now_ms(),
        };
        if let Err(e) = self.store.add_ack(&ack) {
            log::warn!("реакция на звонок не записалась: {e}");
            return;
        }
        self.request_sync(Some(0));
    }

    /// Тихие часы поменяли здесь — отправить на сервер, они общие для всех устройств.
    pub fn quiet_changed_locally(self: &Arc<Self>) {
        if self.account.current().is_none() {
            return;
        }
        self.account.set_settings_dirty(true);
        self.request_sync(None);
    }

    // ------------------------------------------------------------------ обмен

    async fn exchange(&self, session: &Session) -> Result<(), SyncError> {
        self.prepare_content()?;
        for _round in 0..MAX_ROUNDS {
            let conflicted: HashSet<String> = self.store.conflict_ids()?.into_iter().collect();

            let mut changes = Vec::new();
            let mut sent: HashMap<String, ItemRow> = HashMap::new();
            let mut budget = MAX_REQUEST_BYTES;
            let candidates: Vec<ItemRow> =
                self.repo.unsent(MAX_CHANGES * 2)?.into_iter().filter(|r| !conflicted.contains(&r.item.id)).collect();
            for row in &candidates {
                if sent.len() >= MAX_CHANGES {
                    break;
                }
                let base = match self.store.base(&row.item.id)? {
                    Some(text) => serde_json::from_str::<Value>(&text).unwrap_or(Value::Null),
                    None => Value::Null,
                };
                let change = json!({
                    "item": protocol::item_json(&row.item),
                    "base": base,
                    "base_rev": row.rev,
                    "force": false,
                });
                let size = change.to_string().len();
                if size > budget && !sent.is_empty() {
                    break;
                }
                budget = budget.saturating_sub(size);
                changes.push(change);
                sent.insert(row.item.id.clone(), row.clone());
            }

            let deletions = self.store.deletions(MAX_DELETIONS)?;
            let deletions_json: Vec<Value> =
                deletions.iter().map(|d| json!({"id": d.id, "base_rev": d.base_rev, "force": false})).collect();

            let acks = self.store.acks(MAX_ACKS)?;
            let acks_json: Vec<Value> = acks
                .iter()
                .map(|a| {
                    json!({
                        "item_id": a.item_id,
                        "fire_at": time::iso(a.fire_at),
                        "offset_min": a.offset_min,
                        "action": a.action,
                        "snooze_until": a.snooze_until.map(time::iso),
                        "acted_at": time::iso(a.acted_at),
                    })
                })
                .collect();

            let sent_categories: Vec<Category> =
                self.store.categories()?.into_iter().filter(|r| r.dirty).map(|r| r.category).collect();
            let category_deletions = self.store.category_deletions()?;

            let mut request = json!({
                "instance_id": self.account.instance_id(),
                "cursor": self.account.cursor(),
                "changes": changes,
                "deletions": deletions_json,
                "acks": acks_json,
                "limit": PULL_LIMIT,
                "categories_tag": self.account.categories_tag(),
                "category_changes": sent_categories.iter().map(protocol::category_json).collect::<Vec<_>>(),
                "category_deletions": category_deletions,
            });
            let send_settings = self.account.settings_dirty();
            let sent_quiet = self.settings.get().quiet_hours();
            if send_settings {
                request["settings"] = json!({
                    "quiet_enabled": sent_quiet.enabled,
                    "quiet_from": time::hhmm(sent_quiet.from),
                    "quiet_to": time::hhmm(sent_quiet.to),
                });
            }

            let reply = self.api.sync(session, &request).await?;

            if reply.reset {
                // Сервер — другой экземпляр базы: подняли заново или восстановили из копии.
                // Всё своё уходит заново, но не «поверх»: совпавшее сойдётся молча,
                // разошедшееся придёт на выбор. Перезаписывать нельзя: устройство со
                // старыми данными, синхронизированное последним, молча затёрло бы свежие правки.
                self.account.set_instance_id(Some(&reply.instance_id));
                self.account.set_cursor(None);
                self.account.set_categories_tag(None);
                self.store.mark_all_categories_for_upload()?;
                self.repo.mark_all_for_upload()?;
                self.store.clear_bases()?;
                self.store.clear_conflicts()?;
                continue;
            }
            if self.account.instance_id().is_none() {
                self.account.set_instance_id(Some(&reply.instance_id));
            }

            let mut again = false;
            let by_id: HashMap<&str, &Category> = sent_categories.iter().map(|c| (c.id.as_str(), c)).collect();
            for result in &reply.category_results {
                if self.apply_category_result(result, by_id.get(result.id.as_str()).copied())? {
                    again = true;
                }
            }
            if let Some(list) = &reply.categories {
                self.apply_categories(list)?;
            }
            self.account.set_categories_tag(Some(&reply.categories_tag));
            for result in &reply.results {
                if self.apply_result(result, sent.get(&result.id))? {
                    again = true;
                }
            }
            for result in &reply.deletion_results {
                self.apply_deletion_result(result)?;
            }
            if let Some(last) = acks.last() {
                self.store.delete_acks_up_to(last.seq)?;
            }
            // Если тихие часы успели поменять ещё раз, пока шёл запрос, — отметка остаётся.
            if send_settings && self.settings.get().quiet_hours() == sent_quiet {
                self.account.set_settings_dirty(false);
            }

            let pending: HashSet<String> = self.store.deletion_ids()?.into_iter().collect();
            for server in &reply.items {
                self.apply_pulled(server, &pending)?;
            }
            for id in &reply.deleted {
                self.apply_deleted(id)?;
            }
            self.account.set_cursor(Some(&reply.cursor));
            if let Some(quiet) = reply.quiet {
                self.apply_quiet(quiet);
            }
            // Полная перекачка ради содержимого дошла до конца.
            if self.account.content_refresh() && !reply.more {
                self.account.set_content_refresh(false);
                self.account.set_content_ready(true);
            }
            self.upload_pending(session).await?;
            let _ = self.events.send(CoreEvent::Sync);

            let more_to_send =
                candidates.len() > sent.len() || deletions.len() >= MAX_DELETIONS || acks.len() >= MAX_ACKS;
            if !reply.more && !more_to_send && !again {
                break;
            }
        }
        Ok(())
    }

    /// Переход на этап 4. Прежняя версия программы не хранила категории, теги,
    /// чек-листы и вложения, но базы (версии сервера) с ними у неё есть. Правка
    /// записи без них выглядела бы для сервера как «убрали здесь», поэтому до первой
    /// отправки содержимое берётся из баз (один раз), а затем все записи
    /// перекачиваются с сервера — чтобы оно появилось и у тех, чья база его не несёт.
    fn prepare_content(&self) -> Result<(), SyncError> {
        if self.account.content_version() < account::CONTENT_VERSION {
            // Новые поля записи (этап 5 — повтор и история, этап 6 — сумма и способ
            // напоминания): прежняя версия их не хранила — тот же переход, что и на этап 4.
            self.account.set_content_from_bases(false);
            self.account.set_content_refresh(false);
            self.account.set_content_ready(false);
            self.account.set_content_version(account::CONTENT_VERSION);
        }
        if !self.account.content_from_bases() {
            for (id, json) in self.store.bases()? {
                let Ok(value) = serde_json::from_str::<Value>(&json) else { continue };
                let content = protocol::parse_content(&value);
                if content != Content::default() {
                    self.repo.merge_content_from_server(&id, &content)?;
                }
            }
            self.account.set_content_from_bases(true);
        }
        if !self.account.content_ready() && !self.account.content_refresh() {
            self.account.set_cursor(None);
            self.account.set_content_refresh(true);
        }
        Ok(())
    }

    /// Ответ сервера на правку категории. true — нужен ещё один круг обмена.
    fn apply_category_result(&self, result: &CategoryResultEntry, sent: Option<&Category>) -> Result<bool, SyncError> {
        match result.result.as_str() {
            "ok" => {
                if let Some(sent) = sent {
                    self.store.mark_category_synced(sent)?;
                }
            }
            "duplicate" => {
                // Такую же категорию раньше завели на другом устройстве — переходим на неё.
                if let Some(existing) = &result.category {
                    let touched = self.store.replace_category_in_items(&result.id, Some(&existing.id))?;
                    self.store.delete_category(&result.id)?;
                    self.store.put_category(&CategoryRow { category: existing.clone(), dirty: false, known: true })?;
                    if !touched.is_empty() {
                        let _ = self.events.send(CoreEvent::Items { ids: touched, local: false });
                    }
                }
            }
            "gone" => self.store.delete_category_deletion(&result.id)?,
            "rejected" => match &result.category {
                // Имя занято другой категорией — остаётся версия сервера.
                Some(server) => self.store.put_category(&CategoryRow { category: server.clone(), dirty: false, known: true })?,
                None if result.detail.as_deref() == Some(ID_TAKEN) => {
                    // Чужой id (вход под другой учётной записью): категория уходит под новым.
                    if let Some(row) = self.store.category(&result.id)? {
                        let fresh = Category { id: uuid::Uuid::new_v4().to_string(), ..row.category };
                        self.store.put_category(&CategoryRow { category: fresh.clone(), dirty: true, known: false })?;
                        self.store.delete_category(&result.id)?;
                        for id in self.store.replace_category_in_items(&result.id, Some(&fresh.id))? {
                            self.repo.touch(&id)?;
                        }
                        return Ok(true);
                    }
                }
                // Сервер такую правку не примет и в следующий раз — не слать её вечно.
                None => {
                    if let Some(sent) = sent {
                        self.store.mark_category_synced(sent)?;
                    }
                }
            },
            _ => {}
        }
        Ok(false)
    }

    /// Весь список категорий с сервера. Категория, которую сервер уже видел и
    /// которой в списке нет, удалена на другом устройстве.
    fn apply_categories(&self, list: &[Category]) -> Result<(), SyncError> {
        let server: HashSet<&str> = list.iter().map(|c| c.id.as_str()).collect();
        let mut touched = Vec::new();
        for row in self.store.categories()? {
            if server.contains(row.category.id.as_str()) || !row.known || row.dirty {
                continue;
            }
            self.store.delete_category(&row.category.id)?;
            touched.extend(self.store.replace_category_in_items(&row.category.id, None)?);
        }
        for category in list {
            match self.store.category(&category.id)? {
                Some(row) if row.dirty => continue,
                _ => self.store.put_category(&CategoryRow { category: category.clone(), dirty: false, known: true })?,
            }
        }
        if !touched.is_empty() {
            let _ = self.events.send(CoreEvent::Items { ids: touched, local: false });
        }
        Ok(())
    }

    /// Загрузить файлы, добавленные здесь, — когда их описание уже на сервере.
    async fn upload_pending(&self, session: &Session) -> Result<(), SyncError> {
        for (attachment_id, item_id) in self.store.pending_uploads()? {
            let Some(row) = self.repo.raw(&item_id)? else {
                self.store.delete_file(&attachment_id)?;
                continue;
            };
            let Some(attachment) = row.item.content.attachments.iter().find(|a| a.id == attachment_id) else {
                self.repo.files().remove(&attachment_id);
                self.store.delete_file(&attachment_id)?;
                continue;
            };
            // Описание уже на сервере, если оно есть в базе — последней версии, которую сервер принял.
            // База бывает и в нашем виде (после «принято как есть»), поэтому — без полного разбора.
            let on_server = self.store.base(&item_id)?.is_some_and(|text| {
                serde_json::from_str::<Value>(&text).ok().is_some_and(|base| {
                    base.get("attachments")
                        .and_then(Value::as_array)
                        .is_some_and(|list| list.iter().any(|a| a.get("id").and_then(Value::as_str) == Some(&attachment_id)))
                })
            });
            if !on_server {
                continue;
            }
            let content = match self.repo.files().read(&attachment_id) {
                Ok(content) => content,
                Err(e) => {
                    log::warn!("файл вложения пропал с диска ({}): {e}", attachment.name);
                    self.store.delete_file(&attachment_id)?;
                    continue;
                }
            };
            match self.api.upload_attachment(session, &attachment_id, content).await {
                Ok(()) => {
                    self.store.put_file(&attachment_id, &item_id, FileState::Local)?;
                    self.store.kv_del(K_STORAGE_PROBLEM)?;
                }
                Err(ApiError::Server { code: 404, .. }) => continue,
                Err(ApiError::Server { code: 409, .. }) => {
                    // Файл здесь не совпал со своим описанием — повторять бесполезно.
                    log::warn!("файл вложения не совпал с описанием: {}", attachment.name);
                    self.store.put_file(&attachment_id, &item_id, FileState::Local)?;
                }
                Err(ApiError::Server { code: 507, detail }) => {
                    self.store.kv_set(K_STORAGE_PROBLEM, detail.as_deref().unwrap_or("disk"))?;
                    break;
                }
                Err(e) => return Err(e.into()),
            }
        }
        Ok(())
    }

    /// Скачать вложение с сервера (или взять копию, если она уже здесь).
    pub async fn fetch_attachment(&self, item_id: &str, attachment_id: &str) -> Result<std::path::PathBuf, FetchError> {
        let attachment = self
            .repo
            .get(item_id)
            .ok()
            .flatten()
            .and_then(|i| i.content.attachments.into_iter().find(|a| a.id == attachment_id))
            .ok_or(FetchError::Unknown)?;
        if let Some(path) = self.repo.local_file(attachment_id) {
            return Ok(path);
        }
        let session = self.account.current().ok_or(FetchError::NotSignedIn)?;
        let content = match self.api.download_attachment(&session, attachment_id).await {
            Ok(content) => content,
            Err(ApiError::Server { code: 409, .. }) => return Err(FetchError::NotUploaded),
            Err(ApiError::Server { code: 404, .. }) => return Err(FetchError::Unknown),
            Err(ApiError::Offline(_)) => return Err(FetchError::Offline),
            Err(e) => return Err(FetchError::Other(e.to_string())),
        };
        if !attachment.sha256.is_empty() && files::sha256_hex(&content) != attachment.sha256 {
            return Err(FetchError::Damaged);
        }
        self.repo.files().write(attachment_id, &content).map_err(|e| FetchError::Other(e.to_string()))?;
        self.store.put_file(attachment_id, item_id, FileState::Local).map_err(|e| FetchError::Other(e.to_string()))?;
        self.repo.local_file(attachment_id).ok_or_else(|| FetchError::Other("файл не сохранился".into()))
    }

    /// Применить ответ сервера на отправленную правку. true — нужен ещё один круг обмена.
    fn apply_result(&self, result: &SyncResultEntry, sent: Option<&ItemRow>) -> Result<bool, SyncError> {
        let Some(row) = sent else { return Ok(false) };
        let item = &row.item;
        match result.result.as_str() {
            "ok" => {
                let Some(rev) = result.rev else { return Ok(false) };
                self.repo.mark_synced(&item.id, rev, item.updated_at)?;
                // Сервер теперь держит ровно то, что мы отправили, — это и есть новая база.
                self.store.put_base(&item.id, &protocol::item_json(item).to_string())?;
            }
            "merged" => {
                let Some(server) = &result.item else { return Ok(false) };
                let rev = result.rev.unwrap_or(server.rev);
                if self.repo.mark_synced(&item.id, rev, item.updated_at)? {
                    // Здесь с момента отправки ничего не меняли — берём слитую версию.
                    let local = self.repo.get(&item.id)?;
                    self.repo.apply_from_server(&server.to_item(local.as_ref()), rev)?;
                } else {
                    // Поменяли ещё раз — правка уйдёт следующим обменом, а ответ ИИ
                    // (его пишет только сервер) берём уже сейчас.
                    self.repo.set_ai_result(&item.id, server.content.ai_result.as_ref())?;
                }
                self.store.put_base(&item.id, &server.json)?;
            }
            "conflict" => self.store.put_conflict(&Conflict {
                id: item.id.clone(),
                server_json: result.item.as_ref().map(|s| s.json.clone()),
                detail: result.detail.clone(),
                at: now_ms(),
            })?,
            "rejected" if result.detail.as_deref() == Some(ID_TAKEN) => {
                // Вход под другой учётной записью того же сервера: запись уходит туда как новая.
                self.repo.rekey(&item.id)?;
                return Ok(true);
            }
            // Сервер правку не примет и в следующий раз — не слать её вечно.
            _ => {
                self.repo.mark_synced(&item.id, row.rev, item.updated_at)?;
            }
        }
        Ok(false)
    }

    fn apply_deletion_result(&self, result: &SyncResultEntry) -> Result<(), SyncError> {
        if result.result == "conflict" {
            if let Some(server) = &result.item {
                // Пока запись лежала здесь в корзине, её поменяли на другом устройстве — свежая правка важнее.
                self.repo.apply_from_server(&server.to_item(None), server.rev)?;
                self.store.put_base(&server.id, &server.json)?;
            }
        }
        self.store.delete_deletion(&result.id)?;
        Ok(())
    }

    fn apply_pulled(&self, server: &ServerItem, pending: &HashSet<String>) -> Result<(), SyncError> {
        let Some(raw) = self.repo.raw(&server.id)? else {
            if pending.contains(&server.id) {
                return Ok(());
            }
            self.repo.apply_from_server(&server.to_item(None), server.rev)?;
            self.store.put_base(&server.id, &server.json)?;
            return Ok(());
        };
        if raw.rev >= server.rev {
            // Перекачка после обновления: ревизия та же, но содержимое этапа 4 прежняя версия не хранила.
            if self.account.content_refresh() && !raw.dirty && self.store.conflict(&server.id)?.is_none() {
                self.repo.set_content_from_server(&server.id, &server.content)?;
                self.store.put_base(&server.id, &server.json)?;
            }
            return Ok(());
        }
        if let Some(conflict) = self.store.conflict(&server.id)? {
            // Выбор ещё не сделан — показывать будем самую свежую версию сервера.
            self.store.put_conflict(&Conflict { server_json: Some(server.json.clone()), ..conflict })?;
            return Ok(());
        }
        // Здесь есть неотправленная правка: её сольёт сервер при следующей отправке.
        // Ответ ИИ (этап 7) пишет только сервер — его берём сразу, он правке не мешает.
        if raw.dirty {
            self.repo.set_ai_result(&server.id, server.content.ai_result.as_ref())?;
            return Ok(());
        }
        self.repo.apply_from_server(&server.to_item(Some(&raw.item)), server.rev)?;
        self.store.put_base(&server.id, &server.json)?;
        Ok(())
    }

    fn apply_deleted(&self, id: &str) -> Result<(), SyncError> {
        let Some(raw) = self.repo.raw(id)? else { return Ok(()) };
        if raw.dirty {
            self.store.put_conflict(&Conflict {
                id: id.to_string(),
                server_json: None,
                detail: Some(DELETED_ELSEWHERE.to_string()),
                at: now_ms(),
            })?;
            return Ok(());
        }
        self.repo.delete_from_server(id)?;
        self.store.delete_base(id)?;
        self.store.delete_conflict(id)?;
        Ok(())
    }

    fn apply_quiet(&self, incoming: QuietHours) {
        if self.account.settings_dirty() {
            return;
        }
        if self.settings.get().quiet_hours() == incoming {
            return;
        }
        self.settings.update(|s| s.quiet = incoming.into());
        let _ = self.events.send(CoreEvent::Settings);
    }

    /// Сколько правок ждут отправки и какие записи — на выбор.
    pub fn conflicts(&self) -> Vec<Conflict> {
        self.store.conflicts().unwrap_or_default()
    }

    pub fn conflict_for(&self, id: &str) -> Option<Conflict> {
        self.store.conflict(id).ok().flatten()
    }

    /// Запись, которую сервер уже видел (для гашения звонка «записи нет на сервере»).
    pub fn known_to_server(&self, id: &str) -> bool {
        self.repo.raw(id).ok().flatten().is_some_and(|r| r.rev > 0)
    }

    pub fn local_item(&self, id: &str) -> Option<Item> {
        self.repo.get(id).ok().flatten()
    }
}

#[derive(Debug, thiserror::Error)]
enum SyncError {
    #[error(transparent)]
    Api(#[from] ApiError),
    #[error("база: {0}")]
    Store(#[from] rusqlite::Error),
}
