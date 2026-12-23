//! Обращения к серверу. Только HTTPS (кроме проверок на своей машине):
//! адрес приводится к виду https://имя без пути запроса и логина в адресе.

use std::time::Duration;

use reqwest::{Method, StatusCode, Url};
use serde_json::{json, Value};

use crate::account::Session;
use crate::protocol::{self, AckState, FeedState, RemoteDevice, SyncReply};
use crate::time;

/// Срок на загрузку и скачивание файла вложения.
const TRANSFER_TIMEOUT: Duration = Duration::from_secs(15 * 60);

#[derive(Debug, thiserror::Error)]
pub enum ApiError {
    /// Токен отозван или истёк — нужно войти заново.
    #[error("нужен вход")]
    Auth,
    /// Сервер ответил ошибкой; detail — его объяснение, если есть.
    #[error("HTTP {code}: {}", detail.clone().unwrap_or_default())]
    Server { code: u16, detail: Option<String> },
    /// Сеть пропала или сервер недоступен — обычный режим офлайн, а не ошибка.
    #[error("нет связи: {0}")]
    Offline(String),
    #[error("{0}")]
    Protocol(String),
}

impl From<protocol::ProtocolError> for ApiError {
    fn from(e: protocol::ProtocolError) -> Self {
        ApiError::Protocol(e.to_string())
    }
}

pub struct LoginResult {
    pub token: String,
    pub device_id: String,
}

#[derive(Clone)]
pub struct Api {
    http: reqwest::Client,
}

impl Default for Api {
    fn default() -> Self {
        Self::new()
    }
}

impl Api {
    pub fn new() -> Api {
        let http = reqwest::Client::builder()
            .connect_timeout(Duration::from_secs(15))
            .timeout(Duration::from_secs(45))
            .user_agent(concat!("forgetmenot-windows/", env!("CARGO_PKG_VERSION")))
            .build()
            .expect("HTTP-клиент собирается всегда");
        Api { http }
    }

    pub async fn login(&self, server: &str, login: &str, password: &str, device_name: &str) -> Result<LoginResult, ApiError> {
        let body = json!({"login": login, "password": password, "device_name": device_name, "platform": "windows"});
        let reply = self.call(Method::POST, &format!("{server}/api/v1/auth/login"), None, Some(&body)).await?;
        let reply = reply.ok_or_else(|| ApiError::Protocol("пустой ответ на вход".into()))?;
        let token = reply.get("token").and_then(Value::as_str).ok_or_else(|| ApiError::Protocol("token".into()))?;
        let device_id = reply.get("device_id").and_then(Value::as_str).ok_or_else(|| ApiError::Protocol("device_id".into()))?;
        Ok(LoginResult { token: token.to_string(), device_id: device_id.to_string() })
    }

    /// Регистрация из приложения (0.5.1): новый пользователь и сразу вход —
    /// ответ такой же, как у входа.
    pub async fn register(&self, server: &str, login: &str, password: &str, device_name: &str) -> Result<LoginResult, ApiError> {
        let body = json!({"login": login, "password": password, "device_name": device_name, "platform": "windows"});
        let reply = self.call(Method::POST, &format!("{server}/api/v1/auth/register"), None, Some(&body)).await?;
        let reply = reply.ok_or_else(|| ApiError::Protocol("пустой ответ на регистрацию".into()))?;
        let token = reply.get("token").and_then(Value::as_str).ok_or_else(|| ApiError::Protocol("token".into()))?;
        let device_id = reply.get("device_id").and_then(Value::as_str).ok_or_else(|| ApiError::Protocol("device_id".into()))?;
        Ok(LoginResult { token: token.to_string(), device_id: device_id.to_string() })
    }

    pub async fn logout(&self, s: &Session) -> Result<(), ApiError> {
        self.call(Method::POST, &format!("{}/api/v1/auth/logout", s.state.server), Some(&s.token), None).await?;
        Ok(())
    }

    pub async fn sync(&self, s: &Session, request: &Value) -> Result<SyncReply, ApiError> {
        let reply = self.call(Method::POST, &format!("{}/api/v1/sync", s.state.server), Some(&s.token), Some(request)).await?;
        let reply = reply.ok_or_else(|| ApiError::Protocol("пустой ответ на синхронизацию".into()))?;
        Ok(protocol::parse_reply(&reply)?)
    }

    pub async fn ack_state(&self, s: &Session, item_id: &str, fire_at: i64) -> Result<AckState, ApiError> {
        let url = Url::parse_with_params(
            &format!("{}/api/v1/acks", s.state.server),
            &[("item_id", item_id.to_string()), ("fire_at", time::iso(fire_at))],
        )
        .map_err(|e| ApiError::Protocol(e.to_string()))?;
        let reply = self.call_url(Method::GET, url, Some(&s.token), None).await?;
        Ok(protocol::parse_ack_state(&reply.unwrap_or(Value::Null)))
    }

    pub async fn devices(&self, s: &Session) -> Result<Vec<RemoteDevice>, ApiError> {
        let reply = self.call(Method::GET, &format!("{}/api/v1/devices", s.state.server), Some(&s.token), None).await?;
        Ok(protocol::parse_devices(&reply.unwrap_or(Value::Null)))
    }

    pub async fn revoke_device(&self, s: &Session, device_id: &str) -> Result<(), ApiError> {
        let mut url = Url::parse(&format!("{}/api/v1/devices/", s.state.server)).map_err(|e| ApiError::Protocol(e.to_string()))?;
        url.path_segments_mut()
            .map_err(|_| ApiError::Protocol("адрес сервера".into()))?
            .pop_if_empty()
            .push(device_id);
        self.call_url(Method::DELETE, url, Some(&s.token), None).await?;
        Ok(())
    }

    /// Лента календаря (этап 5): включена ли и когда её забирали.
    pub async fn feed_state(&self, s: &Session) -> Result<FeedState, ApiError> {
        let reply = self.call(Method::GET, &format!("{}/api/v1/calendar-feed", s.state.server), Some(&s.token), None).await?;
        Ok(protocol::parse_feed_state(&reply.unwrap_or(Value::Null)))
    }

    /// Включить ленту или заменить ссылку. Ссылка видна только в этом ответе:
    /// сервер хранит хеш токена и показать её второй раз не сможет.
    pub async fn feed_create(&self, s: &Session) -> Result<String, ApiError> {
        let reply = self.call(Method::POST, &format!("{}/api/v1/calendar-feed", s.state.server), Some(&s.token), None).await?;
        let path = reply
            .as_ref()
            .and_then(|r| r.get("path"))
            .and_then(Value::as_str)
            .filter(|p| p.starts_with("/ics/"))
            .ok_or_else(|| ApiError::Protocol("ответ без ссылки".into()))?;
        Ok(format!("{}{}", s.state.server, path))
    }

    pub async fn feed_delete(&self, s: &Session) -> Result<(), ApiError> {
        self.call(Method::DELETE, &format!("{}/api/v1/calendar-feed", s.state.server), Some(&s.token), None).await?;
        Ok(())
    }

    /// Telegram (этап 6): состояние и настройки.
    pub async fn telegram_state(&self, s: &Session) -> Result<protocol::TelegramState, ApiError> {
        let reply = self.call(Method::GET, &format!("{}/api/v1/telegram", s.state.server), Some(&s.token), None).await?;
        Ok(protocol::parse_telegram_state(&reply.unwrap_or(Value::Null)))
    }

    /// Одноразовая ссылка t.me/<бот>?start=<код> — живёт 15 минут.
    pub async fn telegram_link(&self, s: &Session) -> Result<String, ApiError> {
        let reply = self.call(Method::POST, &format!("{}/api/v1/telegram/link", s.state.server), Some(&s.token), None).await?;
        reply
            .as_ref()
            .and_then(|r| r.get("url"))
            .and_then(Value::as_str)
            .filter(|u| u.starts_with("https://t.me/"))
            .map(str::to_string)
            .ok_or_else(|| ApiError::Protocol("ответ без ссылки".into()))
    }

    pub async fn telegram_unlink(&self, s: &Session) -> Result<(), ApiError> {
        self.call(Method::DELETE, &format!("{}/api/v1/telegram/link", s.state.server), Some(&s.token), None).await?;
        Ok(())
    }

    pub async fn telegram_settings(
        &self,
        s: &Session,
        settings: &protocol::TelegramSettings,
    ) -> Result<protocol::TelegramState, ApiError> {
        let body = protocol::telegram_settings_json(settings);
        let reply =
            self.call(Method::PUT, &format!("{}/api/v1/telegram/settings", s.state.server), Some(&s.token), Some(&body)).await?;
        Ok(protocol::parse_telegram_state(&reply.unwrap_or(Value::Null)))
    }

    // --------------------------------------------------------------- ИИ (этап 7)

    /// Последний выпуск программы для Windows в канале обновлений (0.9.0). Нет — None.
    pub async fn latest_release(&self, s: &Session) -> Result<Option<protocol::ReleaseInfo>, ApiError> {
        let reply = self.call(Method::GET, &format!("{}/api/v1/updates/windows", s.state.server), Some(&s.token), None).await?;
        match reply {
            None => Ok(None),
            Some(value) => protocol::parse_release(&value)
                .map(Some)
                .ok_or_else(|| ApiError::Protocol("выпуск не разобран".into())),
        }
    }

    pub async fn ai_state(&self, s: &Session) -> Result<protocol::AiState, ApiError> {
        let reply = self.call(Method::GET, &format!("{}/api/v1/ai", s.state.server), Some(&s.token), None).await?;
        Ok(protocol::parse_ai_state(&reply.unwrap_or(Value::Null)))
    }

    /// Настроить провайдера. Ключ уходит один раз и назад не приходит.
    pub async fn ai_provider(
        &self,
        s: &Session,
        provider: &str,
        change: &protocol::AiProviderChange,
    ) -> Result<protocol::AiState, ApiError> {
        let url = format!("{}/api/v1/ai/providers/{}", s.state.server, known_provider(provider)?);
        let reply = self.call(Method::PUT, &url, Some(&s.token), Some(&protocol::ai_provider_json(change))).await?;
        Ok(protocol::parse_ai_state(&reply.unwrap_or(Value::Null)))
    }

    pub async fn ai_default(&self, s: &Session, provider: &str) -> Result<protocol::AiState, ApiError> {
        let body = json!({"default_provider": known_provider(provider)?});
        let reply =
            self.call(Method::PUT, &format!("{}/api/v1/ai/settings", s.state.server), Some(&s.token), Some(&body)).await?;
        Ok(protocol::parse_ai_state(&reply.unwrap_or(Value::Null)))
    }

    /// «Проверить»: сервер сам спросит модель коротким вопросом — до полутора минут.
    pub async fn ai_test(&self, s: &Session, provider: &str) -> Result<protocol::AiTestResult, ApiError> {
        let url = Url::parse(&format!("{}/api/v1/ai/providers/{}/test", s.state.server, known_provider(provider)?))
            .map_err(|e| ApiError::Protocol(e.to_string()))?;
        let reply = self.call_timed(Method::POST, url, Some(&s.token), None, Some(AI_TEST_TIMEOUT)).await?;
        Ok(protocol::parse_ai_test(&reply.unwrap_or(Value::Null)))
    }

    /// Перенос из платёжного бота: оба CSV из его /export — записи заводит сервер.
    pub async fn import_payments_bot(
        &self,
        s: &Session,
        payments_csv: &str,
        expenses_csv: &str,
    ) -> Result<protocol::ImportResult, ApiError> {
        let body = json!({"payments_csv": payments_csv, "expenses_csv": expenses_csv});
        let reply = self
            .call(Method::POST, &format!("{}/api/v1/import/payments-bot", s.state.server), Some(&s.token), Some(&body))
            .await?;
        Ok(protocol::parse_import_result(&reply.unwrap_or(Value::Null)))
    }

    fn attachment_url(s: &Session, attachment_id: &str) -> Result<Url, ApiError> {
        let mut url =
            Url::parse(&format!("{}/api/v1/attachments/", s.state.server)).map_err(|e| ApiError::Protocol(e.to_string()))?;
        url.path_segments_mut()
            .map_err(|_| ApiError::Protocol("адрес сервера".into()))?
            .pop_if_empty()
            .push(attachment_id);
        Ok(url)
    }

    /// Загрузить содержимое вложения. Файл до 25 МБ идёт по медленной связи
    /// дольше обычного запроса — у загрузки и скачивания свой, длинный срок.
    pub async fn upload_attachment(&self, s: &Session, attachment_id: &str, content: Vec<u8>) -> Result<(), ApiError> {
        let url = Self::attachment_url(s, attachment_id)?;
        let response = self
            .http
            .put(url)
            .bearer_auth(&s.token)
            .header("Content-Type", "application/octet-stream")
            .timeout(TRANSFER_TIMEOUT)
            .body(content)
            .send()
            .await
            .map_err(|e| ApiError::Offline(e.to_string()))?;
        let status = response.status();
        if status == StatusCode::UNAUTHORIZED {
            return Err(ApiError::Auth);
        }
        if !status.is_success() {
            let text = response.text().await.unwrap_or_default();
            return Err(ApiError::Server { code: status.as_u16(), detail: detail_of(&text) });
        }
        Ok(())
    }

    pub async fn download_attachment(&self, s: &Session, attachment_id: &str) -> Result<Vec<u8>, ApiError> {
        let url = Self::attachment_url(s, attachment_id)?;
        let response = self
            .http
            .get(url)
            .bearer_auth(&s.token)
            .timeout(TRANSFER_TIMEOUT)
            .send()
            .await
            .map_err(|e| ApiError::Offline(e.to_string()))?;
        let status = response.status();
        if status == StatusCode::UNAUTHORIZED {
            return Err(ApiError::Auth);
        }
        if !status.is_success() {
            let text = response.text().await.unwrap_or_default();
            return Err(ApiError::Server { code: status.as_u16(), detail: detail_of(&text) });
        }
        let bytes = response.bytes().await.map_err(|e| ApiError::Offline(e.to_string()))?;
        Ok(bytes.to_vec())
    }

    async fn call(&self, method: Method, url: &str, token: Option<&str>, body: Option<&Value>) -> Result<Option<Value>, ApiError> {
        let url = Url::parse(url).map_err(|e| ApiError::Protocol(e.to_string()))?;
        self.call_url(method, url, token, body).await
    }

    async fn call_url(&self, method: Method, url: Url, token: Option<&str>, body: Option<&Value>) -> Result<Option<Value>, ApiError> {
        self.call_timed(method, url, token, body, None).await
    }

    async fn call_timed(
        &self,
        method: Method,
        url: Url,
        token: Option<&str>,
        body: Option<&Value>,
        timeout: Option<Duration>,
    ) -> Result<Option<Value>, ApiError> {
        let mut request = self.http.request(method, url).header("Accept", "application/json");
        if let Some(timeout) = timeout {
            request = request.timeout(timeout);
        }
        if let Some(token) = token {
            request = request.bearer_auth(token);
        }
        if let Some(body) = body {
            request = request.json(body);
        }
        let response = request.send().await.map_err(|e| ApiError::Offline(e.to_string()))?;
        let status = response.status();
        let text = response.text().await.map_err(|e| ApiError::Offline(e.to_string()))?;
        if status == StatusCode::UNAUTHORIZED {
            return Err(ApiError::Auth);
        }
        if !status.is_success() {
            return Err(ApiError::Server { code: status.as_u16(), detail: detail_of(&text) });
        }
        if text.trim().is_empty() {
            return Ok(None);
        }
        serde_json::from_str(&text).map(Some).map_err(|e| ApiError::Protocol(e.to_string()))
    }

    pub fn is_offline(error: &ApiError) -> bool {
        matches!(error, ApiError::Offline(_))
    }
}

/// Сервер ждёт ответа модели до 90 секунд — и ещё немного на дорогу.
const AI_TEST_TIMEOUT: Duration = Duration::from_secs(120);

/// В адрес запроса идут только известные провайдеры.
fn known_provider(provider: &str) -> Result<&str, ApiError> {
    if crate::model::AI_PROVIDERS.contains(&provider) {
        Ok(provider)
    } else {
        Err(ApiError::Protocol(format!("неизвестный провайдер ИИ: {provider}")))
    }
}

fn detail_of(text: &str) -> Option<String> {
    let value: Value = serde_json::from_str(text).ok()?;
    match value.get("detail")? {
        Value::String(s) => Some(s.clone()),
        Value::Null => None,
        other => Some(other.to_string()),
    }
}

/// Адрес сервера в каноническом виде: только https, с именем сервера, без
/// слеша в конце, без логина в адресе и без «?…». None — адрес не годится.
pub fn normalize_server(input: &str) -> Option<String> {
    let text = input.trim();
    if text.is_empty() {
        return None;
    }
    let with_scheme = if text.contains("://") { text.to_string() } else { format!("https://{text}") };
    let url = Url::parse(&with_scheme).ok()?;
    if url.scheme() != "https" || !url.username().is_empty() || url.password().is_some() {
        return None;
    }
    if url.query().is_some() || url.fragment().is_some() {
        return None;
    }
    let host = url.host_str().filter(|h| !h.is_empty())?.to_lowercase();
    let port = url.port().map(|p| format!(":{p}")).unwrap_or_default();
    let path = url.path().trim_end_matches('/');
    Some(format!("https://{host}{port}{path}"))
}

#[cfg(test)]
mod tests {
    use super::normalize_server;

    #[test]
    fn server_address_is_https_only() {
        assert_eq!(normalize_server(" forgetmenot.programulsky.com/ ").as_deref(), Some("https://forgetmenot.programulsky.com"));
        assert_eq!(normalize_server("https://example.com:8443/").as_deref(), Some("https://example.com:8443"));
        assert_eq!(normalize_server("HTTPS://Example.COM").as_deref(), Some("https://example.com"));
        assert_eq!(normalize_server("http://example.com"), None);
        assert_eq!(normalize_server(""), None);
        assert_eq!(normalize_server("https://"), None);
        assert_eq!(normalize_server("https://user:secret@example.com"), None);
        assert_eq!(normalize_server("https://example.com/?x=1"), None);
    }
}
