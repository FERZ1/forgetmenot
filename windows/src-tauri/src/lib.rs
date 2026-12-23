//! forgetmenot для Windows: значок в трее, выдвижная панель у края экрана,
//! звонок поверх всех окон. Записи, расписание и синхронизация — в ядре
//! (fmn-core), здесь — окна, звук и системные мелочи.

mod commands;
mod logfile;
mod main_window;
mod panel;
mod platform;
mod ring;
mod sound;
mod state;
mod tokens;
mod tray;
mod update;
mod zoom;

use std::sync::{Arc, Mutex};
use std::time::Duration;

use fmn_core::account::TokenStore;
use fmn_core::settings::Language;
use fmn_core::sync::SyncStatus;
use fmn_core::time::now_ms;
use fmn_core::{Core, CoreEvent};
use tauri::{AppHandle, DragDropEvent, Emitter, Manager};
use tauri_plugin_autostart::{MacosLauncher, ManagerExt as _};
use tauri_plugin_global_shortcut::{GlobalShortcutExt as _, ShortcutState};
use tokio::sync::broadcast::error::RecvError;
use tokio::sync::Notify;

use crate::panel::Intent;
use crate::ring::Ringer;
use crate::state::{AppState, PanelState};

/// С этим ключом Windows запускает приложение при входе: тогда оно сразу уходит в трей.
const AUTOSTART_ARG: &str = "--autostart";
/// Без связи сервер пробуется чаще, чем при связи.
const SYNC_EVERY: Duration = Duration::from_secs(5 * 60);
const SYNC_RETRY: Duration = Duration::from_secs(30);

pub fn run() {
    let app = tauri::Builder::default()
        // Второй запуск не открывает второй экземпляр, а показывает панель первого.
        .plugin(tauri_plugin_single_instance::init(|app, _args, _cwd| {
            panel::show(app, Intent::None, false);
        }))
        .plugin(
            tauri_plugin_global_shortcut::Builder::new()
                .with_handler(|app, _shortcut, event| {
                    if event.state == ShortcutState::Pressed {
                        on_hotkey(app);
                    }
                })
                .build(),
        )
        .plugin(tauri_plugin_autostart::init(MacosLauncher::LaunchAgent, Some(vec![AUTOSTART_ARG])))
        .plugin(tauri_plugin_dialog::init())
        // Обновление по кнопке (0.9.0). Экранам его команды не открыты: проверку и
        // установку ведут свои команды update_check и update_install.
        .plugin(tauri_plugin_updater::Builder::new().build())
        .setup(|app| {
            setup(app.handle())?;
            Ok(())
        })
        .invoke_handler(tauri::generate_handler![
            commands::snapshot,
            commands::create_item,
            commands::category_create,
            commands::category_update,
            commands::category_delete,
            commands::category_reorder,
            commands::check_add,
            commands::check_set,
            commands::check_remove,
            commands::check_move,
            commands::attach_pick,
            commands::attach_dropped,
            commands::drop_clear,
            commands::attach_remove,
            commands::attach_open,
            commands::attach_save,
            commands::open_url,
            commands::main_open,
            commands::window_start_drag,
            commands::window_minimize,
            commands::window_toggle_maximize,
            commands::window_maximized,
            commands::window_close,
            commands::set_zoom,
            commands::main_intent,
            commands::calendar_repeats,
            commands::feed_state,
            commands::feed_create,
            commands::feed_delete,
            commands::put_item,
            commands::mark_done,
            commands::undo_done,
            commands::record_expense,
            commands::telegram_state,
            commands::telegram_connect,
            commands::telegram_disconnect,
            commands::telegram_settings,
            commands::import_payments_bot,
            commands::ai_state,
            commands::ai_provider,
            commands::ai_default,
            commands::ai_test,
            commands::ai_ask_again,
            commands::set_status,
            commands::postpone_day,
            commands::postpone_hours,
            commands::set_deadline,
            commands::set_pinned,
            commands::trash,
            commands::restore,
            commands::delete_forever,
            commands::empty_trash,
            commands::any_silent,
            commands::update_settings,
            commands::pick_sound,
            commands::sign_in,
            commands::sign_up,
            commands::welcome_skip,
            commands::sign_out,
            commands::sync_now,
            commands::devices,
            commands::revoke_device,
            commands::keep_mine,
            commands::take_server,
            commands::rings,
            commands::ring_done,
            commands::ring_snooze,
            commands::ring_open,
            commands::ring_dismiss,
            commands::reminder_fit,
            commands::test_ring,
            commands::panel_hide,
            commands::panel_pin,
            commands::panel_touched,
            commands::ui_language,
            commands::hotkey_valid,
            commands::update_check,
            commands::update_install,
            commands::quit,
        ])
        .build(tauri::generate_context!())
        .expect("forgetmenot не запустился");

    app.run(|_app, event| {
        // Окна только прячутся; приложение живёт в трее, пока его не закроют из меню.
        if let tauri::RunEvent::ExitRequested { api, code: None, .. } = event {
            api.prevent_exit();
        }
    });
}

fn setup(app: &AppHandle) -> Result<(), Box<dyn std::error::Error>> {
    if let Ok(logs) = app.path().app_log_dir() {
        logfile::init(&logs);
    }
    let dir = app.path().app_data_dir()?;
    std::fs::create_dir_all(&dir)?;
    let tokens: Arc<dyn TokenStore> = if cfg!(windows) {
        Arc::new(tokens::CredentialTokens)
    } else {
        Arc::new(tokens::FileTokens(dir.join("token")))
    };
    let runtime = tauri::async_runtime::handle().inner().clone();
    let core = Arc::new(Core::open(&dir.join("forgetmenot.db"), dir.join("attachments"), tokens, runtime)?);
    let settings = core.settings.get();
    let ringer = Ringer::new(app.clone(), core.clone());
    let lang = match settings.language {
        Language::En => "en",
        _ => "ru",
    };
    app.manage(AppState {
        core,
        ringer,
        updates: update::Updates::new(update::enabled(app)),
        panel: Arc::new(PanelState::default()),
        alarms_wake: Arc::new(Notify::new()),
        ui_dirty: Arc::new(Notify::new()),
        ui_lang: Mutex::new(lang.to_string()),
        dropped: Mutex::new(Vec::new()),
    });

    tray::create(app, lang)?;
    if let Err(e) = apply_hotkey(app, "", &settings.hotkey) {
        log::warn!("горячая клавиша {} не назначилась: {e}", settings.hotkey);
    }
    apply_autostart(app, settings.autostart);
    panel::install_blur_hide(app);

    // Масштаб программы — панели сразу (она создаётся вместе с программой).
    if let Some(panel) = app.get_webview_window(panel::LABEL) {
        let _ = panel.set_zoom(settings.zoom_factor());
    }

    spawn_event_pump(app.clone());
    spawn_ui_emitter(app.clone());
    spawn_scheduler(app.clone());
    spawn_periodic_sync(app.clone());
    update::spawn_checker(app.clone());
    panel::spawn_edge_watcher(app.clone());

    // Запуск при входе в Windows — сразу в трей; запуск вручную — показать панель.
    if !std::env::args().any(|a| a == AUTOSTART_ARG) {
        panel::show(app, Intent::None, false);
    }
    Ok(())
}

/// Файлы, брошенные мышью в окно: пути остаются здесь, экран узнаёт только,
/// сколько их, и решает, к какой записи прикрепить (команда attach_dropped).
pub(crate) fn on_drag_drop(app: &AppHandle, label: &str, event: &DragDropEvent) {
    match event {
        DragDropEvent::Enter { paths, .. } => {
            let _ = app.emit_to(label, "drop-hover", !paths.is_empty());
        }
        DragDropEvent::Drop { paths, .. } => {
            let files: Vec<std::path::PathBuf> = paths.iter().filter(|p| p.is_file()).cloned().collect();
            let count = files.len();
            *app.state::<AppState>().dropped.lock().unwrap_or_else(|p| p.into_inner()) = files;
            let _ = app.emit_to(label, "drop-hover", false);
            if count > 0 {
                let _ = app.emit_to(label, "files-dropped", count);
            }
        }
        DragDropEvent::Leave => {
            let _ = app.emit_to(label, "drop-hover", false);
        }
        _ => {}
    }
}

/// Горячая клавиша: открыть панель с полем новой записи или спрятать её.
fn on_hotkey(app: &AppHandle) {
    let state = app.state::<AppState>();
    let focused = app.get_webview_window(panel::LABEL).and_then(|w| w.is_focused().ok()).unwrap_or(false);
    if state.panel.is_visible() && focused {
        panel::hide(app);
    } else {
        panel::show(app, Intent::QuickAdd, false);
    }
}

/// Сменить горячую клавишу. Пустая строка — без неё.
pub(crate) fn apply_hotkey(app: &AppHandle, old: &str, new: &str) -> Result<(), String> {
    let shortcuts = app.global_shortcut();
    if !old.trim().is_empty() && shortcuts.is_registered(old) {
        shortcuts.unregister(old).map_err(|e| e.to_string())?;
    }
    if new.trim().is_empty() {
        return Ok(());
    }
    shortcuts.register(new).map_err(|e| e.to_string())
}

pub(crate) fn apply_autostart(app: &AppHandle, enabled: bool) {
    let manager = app.autolaunch();
    let result = if enabled { manager.enable() } else { manager.disable() };
    if let Err(e) = result {
        log::warn!("автозапуск не переключился: {e}");
    }
}

/// Что поменялось в ядре — экрану, будильникам и синхронизации.
fn spawn_event_pump(app: AppHandle) {
    let mut events = app.state::<AppState>().core.events.subscribe();
    tauri::async_runtime::spawn(async move {
        loop {
            let event = events.recv().await;
            let state = app.state::<AppState>();
            match event {
                Ok(CoreEvent::Items { ids, local }) => {
                    if local {
                        state.core.sync.request_sync(None);
                    }
                    state.ringer.on_items_changed(&ids, local);
                    state.alarms_wake.notify_one();
                    state.refresh_ui();
                }
                Ok(CoreEvent::Settings) => {
                    state.alarms_wake.notify_one();
                    state.refresh_ui();
                }
                Ok(CoreEvent::Sync) => state.refresh_ui(),
                Err(RecvError::Lagged(_)) => {
                    state.alarms_wake.notify_one();
                    state.refresh_ui();
                }
                Err(RecvError::Closed) => return,
            }
        }
    });
}

/// Экран получает свежий снимок, когда что-то поменялось; пачка изменений — одним снимком.
fn spawn_ui_emitter(app: AppHandle) {
    let dirty = app.state::<AppState>().ui_dirty.clone();
    tauri::async_runtime::spawn(async move {
        loop {
            dirty.notified().await;
            tokio::time::sleep(Duration::from_millis(60)).await;
            let state = app.state::<AppState>();
            let autostart = app.autolaunch().is_enabled().unwrap_or(false);
            let snapshot = state::snapshot(&state, autostart);
            let _ = app.emit_to(panel::LABEL, "state", &snapshot);
            if app.get_webview_window(main_window::LABEL).is_some() {
                let _ = app.emit_to(main_window::LABEL, "state", &snapshot);
            }
        }
    });
}

/// Будильники: всё, что должно прозвенеть, звенит; дальше — сон до следующего
/// срабатывания, но не дольше 15 секунд: компьютер мог уснуть, часы — сдвинуться.
fn spawn_scheduler(app: AppHandle) {
    tauri::async_runtime::spawn(async move {
        loop {
            let wake = {
                let state = app.state::<AppState>();
                let now = now_ms();
                // Невыполненный раз повторяющейся задачи сменяется следующим —
                // до его первого напоминания, чтобы оно успело прозвенеть.
                if let Err(e) = state.core.repo.advance_repeats(now) {
                    log::warn!("повторы не сдвинулись: {e}");
                }
                let items = state.core.repo.schedulable().unwrap_or_default();
                let quiet = state.core.settings.get().quiet_hours();
                let (due, next) = state.core.alarms.scan(&items, &quiet, now);
                for fire in due {
                    state.ringer.fire(fire);
                }
                let wait = next.map_or(15_000, |at| (at - now_ms()).clamp(50, 15_000));
                (state.alarms_wake.clone(), Duration::from_millis(wait as u64))
            };
            tokio::select! {
                _ = tokio::time::sleep(wake.1) => {}
                _ = wake.0.notified() => {}
            }
        }
    });
}

/// Синхронизация раз в 5 минут, а без связи — раз в 30 секунд; сразу — после сна компьютера.
fn spawn_periodic_sync(app: AppHandle) {
    tauri::async_runtime::spawn(async move {
        tokio::time::sleep(Duration::from_secs(2)).await;
        let mut last_sync = 0i64;
        let mut last_tick = now_ms();
        loop {
            let now = now_ms();
            let slept = now - last_tick > 2 * 60_000;
            last_tick = now;
            {
                let state = app.state::<AppState>();
                let failing = matches!(state.core.sync.status(), SyncStatus::Offline { .. } | SyncStatus::Failed { .. });
                let due = if failing { SYNC_RETRY } else { SYNC_EVERY };
                if slept || now - last_sync >= due.as_millis() as i64 {
                    last_sync = now;
                    let _ = state.core.repo.purge_trash(now);
                    state.core.sync.request_sync(Some(0));
                }
            }
            tokio::time::sleep(SYNC_RETRY).await;
        }
    });
}
