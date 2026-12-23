//! Вход на сервер с этого компьютера и состояние синхронизации.
//!
//! Токен устройства хранится не в базе, а в хранилище секретов системы
//! (на Windows — диспетчер учётных данных): его выдаёт [`TokenStore`].

use std::sync::{Arc, RwLock};

use serde::{Deserialize, Serialize};

use crate::store::Store;

pub const DEFAULT_SERVER: &str = "https://forgetmenot.programulsky.com";

#[derive(Clone, Debug, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct AccountState {
    pub server: String,
    pub login: String,
    pub device_name: String,
    pub device_id: String,
}

/// Вошедшее устройство: адрес, логин и токен.
#[derive(Clone, Debug, PartialEq, Eq)]
pub struct Session {
    pub state: AccountState,
    pub token: String,
}

/// Где лежит токен устройства.
pub trait TokenStore: Send + Sync {
    fn load(&self) -> Option<String>;
    fn save(&self, token: &str) -> Result<(), String>;
    fn clear(&self);
}

/// Токен в памяти — для проверок.
#[derive(Default)]
pub struct MemoryTokens(RwLock<Option<String>>);

impl TokenStore for MemoryTokens {
    fn load(&self) -> Option<String> {
        self.0.read().unwrap_or_else(|p| p.into_inner()).clone()
    }

    fn save(&self, token: &str) -> Result<(), String> {
        *self.0.write().unwrap_or_else(|p| p.into_inner()) = Some(token.to_string());
        Ok(())
    }

    fn clear(&self) {
        *self.0.write().unwrap_or_else(|p| p.into_inner()) = None;
    }
}

const K_STATE: &str = "account";
const K_SERVER: &str = "last_server";
const K_LOGIN: &str = "last_login";
const K_BOUND: &str = "bound_to";
const K_NEEDS_LOGIN: &str = "needs_login";
const K_WELCOME_SKIPPED: &str = "welcome_skipped";
const K_CURSOR: &str = "cursor";
const K_INSTANCE: &str = "instance_id";
const K_CATEGORIES_TAG: &str = "categories_tag";
const K_SETTINGS_DIRTY: &str = "settings_dirty";
const K_LAST_SYNC: &str = "last_sync_at";
const K_CONTENT_FROM_BASES: &str = "content_from_bases";
const K_CONTENT_REFRESH: &str = "content_refresh";
const K_CONTENT_READY: &str = "content_ready";
const K_CONTENT_VERSION: &str = "content_version";

/// Набор полей записи, который хранит эта версия программы. Вырос — содержимое
/// записей перекачивается заново (как при переходе на этап 4): 5 — повтор и
/// история, 6 — сумма и способ напоминания, 7 — запрос к ИИ и ответ на него,
/// 8 — запись-сервер, 9 — режим запроса к ИИ (глубокий анализ), 10 — закрепление.
pub const CONTENT_VERSION: i64 = 10;

pub struct Account {
    store: Arc<Store>,
    tokens: Arc<dyn TokenStore>,
    session: RwLock<Option<Session>>,
}

impl Account {
    pub fn new(store: Arc<Store>, tokens: Arc<dyn TokenStore>) -> Account {
        let state = store
            .kv_get(K_STATE)
            .ok()
            .flatten()
            .and_then(|json| serde_json::from_str::<AccountState>(&json).ok());
        let session = match (state, tokens.load()) {
            (Some(state), Some(token)) if !token.is_empty() => Some(Session { state, token }),
            _ => None,
        };
        Account { store, tokens, session: RwLock::new(session) }
    }

    pub fn current(&self) -> Option<Session> {
        self.session.read().unwrap_or_else(|p| p.into_inner()).clone()
    }

    pub fn sign_in(&self, state: AccountState, token: &str) -> Result<(), String> {
        self.tokens.save(token)?;
        let json = serde_json::to_string(&state).map_err(|e| e.to_string())?;
        self.set(K_STATE, &json);
        self.set(K_SERVER, &state.server);
        self.set(K_LOGIN, &state.login);
        self.set_flag(K_NEEDS_LOGIN, false);
        *self.session.write().unwrap_or_else(|p| p.into_inner()) = Some(Session { state, token: token.to_string() });
        Ok(())
    }

    /// Выход: токен забывается, задачи на компьютере остаются. Стартовый экран
    /// после выхода не возвращается — войти снова можно в «Учётной записи».
    pub fn sign_out(&self) {
        self.tokens.clear();
        let _ = self.store.kv_del(K_STATE);
        self.set_flag(K_NEEDS_LOGIN, false);
        self.set_flag(K_WELCOME_SKIPPED, true);
        *self.session.write().unwrap_or_else(|p| p.into_inner()) = None;
    }

    pub fn last_server(&self) -> String {
        self.get(K_SERVER).unwrap_or_else(|| DEFAULT_SERVER.to_string())
    }

    pub fn last_login(&self) -> String {
        self.get(K_LOGIN).unwrap_or_default()
    }

    /// Стартовый экран «Вход / Регистрация» (0.5.1): виден, пока компьютер не
    /// вошёл на сервер и человек не выбрал «Пока без сервера».
    pub fn show_welcome(&self) -> bool {
        self.current().is_none() && !self.flag(K_WELCOME_SKIPPED)
    }

    pub fn skip_welcome(&self) {
        self.set_flag(K_WELCOME_SKIPPED, true);
    }

    /// С какой учётной записью («сервер|логин») сверены ревизии, курсор и базы.
    pub fn bound_to(&self) -> Option<String> {
        self.get(K_BOUND)
    }

    pub fn set_bound_to(&self, key: &str) {
        self.set(K_BOUND, key);
    }

    /// Сервер больше не принимает токен этого устройства.
    pub fn needs_login(&self) -> bool {
        self.flag(K_NEEDS_LOGIN)
    }

    pub fn set_needs_login(&self, value: bool) {
        self.set_flag(K_NEEDS_LOGIN, value);
    }

    pub fn cursor(&self) -> Option<String> {
        self.get(K_CURSOR)
    }

    pub fn set_cursor(&self, value: Option<&str>) {
        self.set_opt(K_CURSOR, value);
    }

    pub fn instance_id(&self) -> Option<String> {
        self.get(K_INSTANCE)
    }

    pub fn set_instance_id(&self, value: Option<&str>) {
        self.set_opt(K_INSTANCE, value);
    }

    /// Версия списка категорий, которую сервер присылал последней.
    pub fn categories_tag(&self) -> Option<String> {
        self.get(K_CATEGORIES_TAG)
    }

    pub fn set_categories_tag(&self, value: Option<&str>) {
        self.set_opt(K_CATEGORIES_TAG, value);
    }

    /// Переход на этап 4 (один раз после обновления): содержимое записей восстановлено
    /// из баз — версий сервера, которые прежняя версия видела, но не хранила.
    pub fn content_from_bases(&self) -> bool {
        self.flag(K_CONTENT_FROM_BASES)
    }

    pub fn set_content_from_bases(&self, value: bool) {
        self.set_flag(K_CONTENT_FROM_BASES, value);
    }

    /// Идёт полная перекачка записей ради их содержимого (продолжается после обрыва связи).
    pub fn content_refresh(&self) -> bool {
        self.flag(K_CONTENT_REFRESH)
    }

    pub fn set_content_refresh(&self, value: bool) {
        self.set_flag(K_CONTENT_REFRESH, value);
    }

    /// Перекачка закончена: содержимое всех записей здесь.
    pub fn content_ready(&self) -> bool {
        self.flag(K_CONTENT_READY)
    }

    pub fn set_content_ready(&self, value: bool) {
        self.set_flag(K_CONTENT_READY, value);
    }

    /// Какой набор полей содержимого уже перекачан (см. [`CONTENT_VERSION`]).
    pub fn content_version(&self) -> i64 {
        self.get(K_CONTENT_VERSION).and_then(|v| v.parse().ok()).unwrap_or(0)
    }

    pub fn set_content_version(&self, value: i64) {
        self.set_opt(K_CONTENT_VERSION, Some(&value.to_string()));
    }

    /// Тихие часы поменяли здесь и ещё не отправили на сервер.
    pub fn settings_dirty(&self) -> bool {
        self.flag(K_SETTINGS_DIRTY)
    }

    pub fn set_settings_dirty(&self, value: bool) {
        self.set_flag(K_SETTINGS_DIRTY, value);
    }

    pub fn last_sync_at(&self) -> i64 {
        self.get(K_LAST_SYNC).and_then(|v| v.parse().ok()).unwrap_or(0)
    }

    pub fn set_last_sync_at(&self, value: i64) {
        self.set(K_LAST_SYNC, &value.to_string());
    }

    fn get(&self, key: &str) -> Option<String> {
        self.store.kv_get(key).ok().flatten()
    }

    fn set(&self, key: &str, value: &str) {
        if let Err(e) = self.store.kv_set(key, value) {
            log::warn!("не записалось {key}: {e}");
        }
    }

    fn set_opt(&self, key: &str, value: Option<&str>) {
        match value {
            Some(v) => self.set(key, v),
            None => {
                let _ = self.store.kv_del(key);
            }
        }
    }

    fn flag(&self, key: &str) -> bool {
        self.get(key).as_deref() == Some("1")
    }

    fn set_flag(&self, key: &str, value: bool) {
        self.set(key, if value { "1" } else { "0" });
    }
}
