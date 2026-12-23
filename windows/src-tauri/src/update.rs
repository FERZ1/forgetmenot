//! Обновление по кнопке (0.9.0): программа сама узнаёт о новой версии на своём
//! сервере forgetmenot и ставит её по «Установить».
//!
//! Проверка идёт через ядро — с тем же входом и теми же ошибками, что у
//! синхронизации: есть ли на сервере версия новее этой. Установка — плагином
//! обновлений Tauri: он скачивает установщик с токеном устройства, проверяет его
//! подпись открытым ключом, зашитым в программу при сборке, и только тогда
//! запускает установщик. Тот ставит новую версию поверх прежней (задачи остаются)
//! и запускает программу снова. Подпись не сошлась — не ставится ничего: свой
//! файл не подсунет даже захваченный сервер, а версия, вписанная в подпись,
//! должна совпасть с объявленной — старую сборку под видом новой тоже не выдать.

use std::sync::{Arc, Mutex};
use std::time::Duration;

use fmn_core::protocol;
use fmn_core::sync::ServiceError;
use fmn_core::time::now_ms;
use serde::Serialize;
use tauri::{AppHandle, Manager, Url};
use tauri_plugin_updater::{Error as UpdaterError, UpdaterExt as _};

use crate::state::AppState;

/// Номер сборки — число коммитов в main, его задаёт GitHub Actions. У своей сборки номера нет.
pub const BUILD: Option<&str> = option_env!("FMN_BUILD");
/// Первая проверка — через минуту после запуска, дальше — раз в шесть часов.
const FIRST_CHECK: Duration = Duration::from_secs(60);
const CHECK_EVERY: Duration = Duration::from_secs(6 * 60 * 60);
/// Сколько ждать ответа сервера на проверку; скачивание — без предела.
const REQUEST_TIMEOUT: Duration = Duration::from_secs(60);

/// Что с обновлением — для экрана.
#[derive(Clone, Debug, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct UpdateDto {
    /// off — сборка без ключа обновлений; idle — ещё не проверяли; checking;
    /// latest — стоит последняя версия; available — есть новее; downloading;
    /// installing — установщик запущен, программа сейчас закроется; error.
    pub stage: String,
    pub version: Option<String>,
    pub notes: Option<String>,
    pub size: i64,
    pub received: u64,
    pub total: Option<u64>,
    /// Почему не вышло: notSignedIn, needsLogin, offline, notConfigured, server,
    /// foreign, signature, download, install, unknown.
    pub error: Option<String>,
    pub checked_at: Option<i64>,
}

pub struct Updates {
    state: Mutex<UpdateDto>,
    /// Проверка и установка не идут одновременно.
    busy: tokio::sync::Mutex<()>,
}

impl Updates {
    pub fn new(enabled: bool) -> Arc<Updates> {
        Arc::new(Updates {
            state: Mutex::new(UpdateDto {
                stage: if enabled { "idle" } else { "off" }.into(),
                version: None,
                notes: None,
                size: 0,
                received: 0,
                total: None,
                error: None,
                checked_at: None,
            }),
            busy: tokio::sync::Mutex::new(()),
        })
    }

    pub fn get(&self) -> UpdateDto {
        self.state.lock().unwrap_or_else(|p| p.into_inner()).clone()
    }

    fn set(&self, change: impl FnOnce(&mut UpdateDto)) {
        change(&mut self.state.lock().unwrap_or_else(|p| p.into_inner()));
    }

    fn fail(&self, code: &str) -> String {
        self.set(|u| {
            u.stage = "error".into();
            u.error = Some(code.into());
        });
        code.to_string()
    }
}

/// Открытый ключ обновлений, зашитый при сборке: tauri.conf.json → plugins →
/// updater → pubkey (в GitHub Actions — из переменной TAURI_UPDATER_PUBKEY).
/// Пусто — сборка без обновления по кнопке: новую версию ставят вручную.
pub fn enabled(app: &AppHandle) -> bool {
    app.config()
        .plugins
        .0
        .get("updater")
        .and_then(|u| u.get("pubkey"))
        .and_then(|k| k.as_str())
        .is_some_and(|k| !k.trim().is_empty())
}

fn service_code(error: &ServiceError) -> &'static str {
    match error {
        ServiceError::NotSignedIn => "notSignedIn",
        ServiceError::NeedsLogin => "needsLogin",
        ServiceError::Offline => "offline",
        ServiceError::NotConfigured => "notConfigured",
        _ => "unknown",
    }
}

fn updater_code(error: &UpdaterError) -> &'static str {
    match error {
        UpdaterError::Minisign(_) | UpdaterError::SignedVersionMismatch { .. } | UpdaterError::MissingSignedVersion => {
            "signature"
        }
        UpdaterError::InvalidUpdaterFormat => "signature",
        // Сервер ответил не выпуском (например, вход истёк): плагин не говорит, что именно.
        UpdaterError::ReleaseNotFound => "server",
        UpdaterError::Reqwest(_) | UpdaterError::Network(_) => "download",
        UpdaterError::Io(_) | UpdaterError::Tauri(_) | UpdaterError::TempDirNotFound => "install",
        _ => "unknown",
    }
}

/// Скачивать установщик можно только с того же сервера, на который вошла
/// программа: туда же уходит токен устройства.
fn same_origin(a: &Url, b: &Url) -> bool {
    a.scheme() == b.scheme() && a.host_str() == b.host_str() && a.port_or_known_default() == b.port_or_known_default()
}

/// Есть ли на сервере версия новее. Сама по себе (manual = false) ошибкой не
/// шумит: найденное раньше обновление остаётся на экране, пока связи нет.
pub async fn check(app: &AppHandle, manual: bool) -> UpdateDto {
    let state = app.state::<AppState>();
    let updates = state.updates.clone();
    if !enabled(app) {
        return updates.get();
    }
    let Ok(_guard) = updates.busy.try_lock() else { return updates.get() };
    if manual {
        updates.set(|u| {
            u.stage = "checking".into();
            u.error = None;
        });
        state.refresh_ui();
    }
    let result = state.core.sync.latest_release().await;
    let installed = app.package_info().version.to_string();
    updates.set(|u| {
        u.checked_at = Some(now_ms());
        match result {
            Ok(Some(release)) if protocol::newer_version(&installed, &release.version) => {
                u.stage = "available".into();
                u.version = Some(release.version);
                u.notes = Some(release.notes).filter(|n| !n.is_empty());
                u.size = release.size;
                u.error = None;
            }
            Ok(_) => {
                u.stage = "latest".into();
                u.version = None;
                u.notes = None;
                u.error = None;
            }
            Err(_) if !manual && u.stage == "available" => {}
            Err(e) => {
                u.stage = "error".into();
                u.error = Some(service_code(&e).into());
            }
        }
    });
    state.refresh_ui();
    updates.get()
}

/// «Установить»: скачать, проверить подпись и запустить установщик. При удаче
/// программа закрывается сама — сюда возвращаются только с ошибкой.
pub async fn install(app: &AppHandle) -> Result<(), String> {
    let state = app.state::<AppState>();
    let updates = state.updates.clone();
    if !enabled(app) {
        return Err(updates.fail("off"));
    }
    let Ok(_guard) = updates.busy.try_lock() else { return Err("busy".into()) };
    let Some(session) = state.core.account.current() else { return Err(updates.fail("notSignedIn")) };
    let server = session.state.server.trim_end_matches('/').to_string();
    let (Ok(origin), Ok(endpoint)) = (Url::parse(&server), Url::parse(&format!("{server}/api/v1/updates/windows")))
    else {
        return Err(updates.fail("unknown"));
    };

    updates.set(|u| {
        u.stage = "downloading".into();
        u.received = 0;
        u.total = None;
        u.error = None;
    });
    state.refresh_ui();

    // Перед выходом — убрать значок из трея: иначе он висит, пока на него не наведут мышь.
    let leaving = app.clone();
    let updater = app
        .updater_builder()
        .endpoints(vec![endpoint])
        .and_then(|b| b.header("Authorization", format!("Bearer {}", session.token)))
        .map(|b| {
            b.timeout(REQUEST_TIMEOUT).on_before_exit(move || {
                log::info!("обновление: установщик запущен, программа закрывается");
                let _ = leaving.remove_tray_by_id(crate::tray::ID);
            })
        })
        .and_then(|b| b.build());
    let updater = match updater {
        Ok(updater) => updater,
        Err(e) => {
            log::warn!("обновление: не собралось: {e}");
            return Err(updates.fail(updater_code(&e)));
        }
    };
    let update = match updater.check().await {
        Ok(Some(update)) => update,
        Ok(None) => {
            updates.set(|u| {
                u.stage = "latest".into();
                u.version = None;
                u.notes = None;
            });
            state.refresh_ui();
            return Ok(());
        }
        Err(e) => {
            log::warn!("обновление: проверка не удалась: {e}");
            return Err(updates.fail(updater_code(&e)));
        }
    };
    if !same_origin(&update.download_url, &origin) {
        log::warn!("обновление: сервер предложил скачать файл с другого адреса — не скачиваю");
        return Err(updates.fail("foreign"));
    }

    log::info!("обновление: ставлю {}", update.version);
    let mut received: u64 = 0;
    let mut shown: u64 = 0;
    let progress = updates.clone();
    let finished = updates.clone();
    let ui = app.clone();
    let ui_done = app.clone();
    let result = update
        .download_and_install(
            move |chunk, total| {
                received += chunk as u64;
                // Экран — не чаще чем на каждый процент.
                let step = total.map_or(512 * 1024, |t| (t / 100).max(1));
                if received - shown >= step || total == Some(received) {
                    shown = received;
                    progress.set(|u| {
                        u.received = received;
                        u.total = total;
                    });
                    ui.state::<AppState>().refresh_ui();
                }
            },
            move || {
                finished.set(|u| u.stage = "installing".into());
                ui_done.state::<AppState>().refresh_ui();
            },
        )
        .await;
    match result {
        Ok(()) => Ok(()),
        Err(e) => {
            log::warn!("обновление: не поставилось: {e}");
            let code = updates.fail(updater_code(&e));
            state.refresh_ui();
            Err(code)
        }
    }
}

/// Проверка сама: через минуту после запуска и дальше раз в шесть часов —
/// только если программа вошла на сервер.
pub fn spawn_checker(app: AppHandle) {
    if !enabled(&app) {
        return;
    }
    tauri::async_runtime::spawn(async move {
        tokio::time::sleep(FIRST_CHECK).await;
        loop {
            if app.state::<AppState>().core.account.current().is_some() {
                check(&app, false).await;
            }
            tokio::time::sleep(CHECK_EVERY).await;
        }
    });
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn download_only_from_the_same_server() {
        let server = Url::parse("https://forgetmenot.example.com").unwrap();
        let ok = Url::parse("https://forgetmenot.example.com/api/v1/updates/windows/512").unwrap();
        let port = Url::parse("https://forgetmenot.example.com:443/api/v1/updates/windows/512").unwrap();
        let other = Url::parse("https://evil.example.net/api/v1/updates/windows/512").unwrap();
        let plain = Url::parse("http://forgetmenot.example.com/api/v1/updates/windows/512").unwrap();
        assert!(same_origin(&ok, &server) && same_origin(&port, &server));
        assert!(!same_origin(&other, &server) && !same_origin(&plain, &server));
    }
}
