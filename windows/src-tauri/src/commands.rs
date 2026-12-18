//! Команды экрана. Экран сам в сеть не ходит и к файлам не обращается:
//! всё — через эти команды.

use std::path::Path;
use std::sync::atomic::Ordering;

use fmn_core::api::normalize_server;
use fmn_core::model::{Item, Priority, Status};
use fmn_core::protocol::RemoteDevice;
use fmn_core::reminders;
use fmn_core::settings::{Settings, SoundMode};
use fmn_core::sync::SyncStatus;
use fmn_core::time::now_ms;
use tauri::{AppHandle, State};
use tauri_plugin_autostart::ManagerExt as _;
use tauri_plugin_dialog::DialogExt as _;
use tauri_plugin_global_shortcut::GlobalShortcutExt as _;

use crate::panel;
use crate::ring::RingsView;
use crate::state::{self, AppState, Snapshot};
use crate::tray;

type R<T> = Result<T, String>;

fn err(e: impl std::fmt::Display) -> String {
    e.to_string()
}

#[tauri::command]
pub fn snapshot(app: AppHandle, state: State<'_, AppState>) -> R<Snapshot> {
    let autostart = app.autolaunch().is_enabled().unwrap_or(false);
    Ok(state::snapshot(&state, autostart))
}

#[tauri::command]
pub fn create_item(
    state: State<'_, AppState>,
    title: String,
    body: String,
    deadline_at: Option<i64>,
    priority: Priority,
    reminders: Vec<i32>,
) -> R<Item> {
    if title.trim().is_empty() {
        return Err("пустой заголовок".into());
    }
    state.core.repo.create(&title, &body, deadline_at, priority, &reminders, now_ms()).map_err(err)
}

/// Записать задачу целиком: правка в редакторе и «Отменить».
#[tauri::command]
pub fn put_item(state: State<'_, AppState>, item: Item) -> R<()> {
    if item.title.trim().is_empty() {
        return Err("пустой заголовок".into());
    }
    state.core.repo.put(&item).map_err(err)
}

/// Возвращает прежнюю версию — для «Отменить».
#[tauri::command]
pub fn mark_done(state: State<'_, AppState>, id: String) -> R<Option<Item>> {
    Ok(state.core.repo.mark_done(&id, now_ms()).map_err(err)?.map(|(before, _)| before))
}

#[tauri::command]
pub fn set_status(state: State<'_, AppState>, id: String, status: Status) -> R<()> {
    state.core.repo.set_status(&id, status, now_ms()).map_err(err)?;
    Ok(())
}

#[tauri::command]
pub fn postpone_day(state: State<'_, AppState>, id: String) -> R<Option<i64>> {
    state.core.repo.postpone_by_day(&id, now_ms()).map_err(err)
}

#[tauri::command]
pub fn postpone_hours(state: State<'_, AppState>, id: String, hours: i64) -> R<Option<i64>> {
    state.core.repo.postpone_by_hours(&id, hours.clamp(1, 24 * 30), now_ms()).map_err(err)
}

#[tauri::command]
pub fn set_deadline(state: State<'_, AppState>, id: String, deadline_at: i64) -> R<()> {
    state.core.repo.reschedule(&id, deadline_at, now_ms()).map_err(err)?;
    Ok(())
}

/// Возвращает прежнюю версию — для «Отменить».
#[tauri::command]
pub fn trash(state: State<'_, AppState>, id: String) -> R<Option<Item>> {
    Ok(state.core.repo.trash(&id, now_ms()).map_err(err)?.map(|(before, _)| before))
}

#[tauri::command]
pub fn restore(state: State<'_, AppState>, id: String) -> R<()> {
    state.core.repo.restore(&id, now_ms()).map_err(err)?;
    Ok(())
}

#[tauri::command]
pub fn delete_forever(state: State<'_, AppState>, id: String) -> R<()> {
    state.core.repo.delete_forever(&id, now_ms()).map_err(err)
}

#[tauri::command]
pub fn empty_trash(state: State<'_, AppState>) -> R<usize> {
    state.core.repo.empty_trash(now_ms()).map_err(err)
}

/// Попадёт ли хоть одно напоминание в тихие часы — подсказка в редакторе.
#[tauri::command]
pub fn any_silent(state: State<'_, AppState>, deadline_at: Option<i64>, reminders: Vec<i32>, priority: Priority) -> R<bool> {
    let quiet = state.core.settings.get().quiet_hours();
    Ok(reminders::any_silent(deadline_at, &reminders, now_ms(), priority, &quiet))
}

#[tauri::command]
pub fn update_settings(app: AppHandle, state: State<'_, AppState>, settings: Settings) -> R<Settings> {
    let previous = state.core.settings.get();
    let (_, next) = state.core.settings.update(|s| *s = settings);

    if next.hotkey != previous.hotkey {
        if let Err(e) = crate::apply_hotkey(&app, &previous.hotkey, &next.hotkey) {
            // Клавиша занята другой программой или записана неверно — остаётся прежняя.
            crate::apply_hotkey(&app, &next.hotkey, &previous.hotkey).ok();
            state.core.settings.update(|s| s.hotkey = previous.hotkey.clone());
            state.refresh_ui();
            return Err(format!("hotkey:{e}"));
        }
    }
    if next.autostart != previous.autostart {
        crate::apply_autostart(&app, next.autostart);
    }
    if next.quiet_hours() != previous.quiet_hours() {
        state.core.sync.quiet_changed_locally();
        state.alarms_wake.notify_one();
    }
    state.refresh_ui();
    Ok(next)
}

/// Свой файл звонка: системное окно выбора файла.
#[tauri::command]
pub async fn pick_sound(app: AppHandle, state: State<'_, AppState>) -> R<Option<Settings>> {
    state.panel.dialog.store(true, Ordering::SeqCst);
    let handle = app.clone();
    let picked = tauri::async_runtime::spawn_blocking(move || {
        handle
            .dialog()
            .file()
            .add_filter("Звук / Sound", &["wav", "mp3"])
            .blocking_pick_file()
    })
    .await
    .map_err(err)?;
    state.panel.dialog.store(false, Ordering::SeqCst);
    let Some(path) = picked.and_then(|p| p.into_path().ok()) else { return Ok(None) };
    let title = Path::new(&path).file_stem().map(|s| s.to_string_lossy().into_owned());
    let path = path.to_string_lossy().into_owned();
    let (_, next) = state.core.settings.update(|s| {
        s.sound_mode = SoundMode::Custom;
        s.sound_path = Some(path);
        s.sound_title = title;
    });
    state.refresh_ui();
    Ok(Some(next))
}

#[tauri::command]
pub async fn sign_in(
    state: State<'_, AppState>,
    server: String,
    login: String,
    password: String,
    device_name: String,
) -> R<()> {
    let Some(server) = normalize_server(&server) else { return Err("badServer".into()) };
    let login = login.trim().to_string();
    if login.is_empty() || password.is_empty() {
        return Err("fillAll".into());
    }
    let name: String = device_name.trim().chars().take(100).collect();
    let name = if name.is_empty() { state::default_device_name() } else { name };
    let result = state.core.sync.sign_in(&server, &login, &password, &name).await;
    state.refresh_ui();
    result.map_err(|problem| serde_json::to_value(problem).ok().and_then(|v| v.as_str().map(String::from)).unwrap_or_default())
}

#[tauri::command]
pub async fn sign_out(state: State<'_, AppState>) -> R<()> {
    state.core.sync.sign_out().await;
    state.refresh_ui();
    Ok(())
}

#[tauri::command]
pub async fn sync_now(state: State<'_, AppState>) -> R<SyncStatus> {
    let status = state.core.sync.sync_now().await;
    state.refresh_ui();
    Ok(status)
}

#[tauri::command]
pub async fn devices(state: State<'_, AppState>) -> R<Option<Vec<RemoteDevice>>> {
    Ok(state.core.sync.devices().await)
}

#[tauri::command]
pub async fn revoke_device(state: State<'_, AppState>, id: String) -> R<bool> {
    Ok(state.core.sync.revoke_device(&id).await)
}

#[tauri::command]
pub fn keep_mine(state: State<'_, AppState>, id: String) -> R<()> {
    state.core.sync.keep_mine(&id).map_err(err)?;
    state.refresh_ui();
    Ok(())
}

#[tauri::command]
pub fn take_server(state: State<'_, AppState>, id: String) -> R<()> {
    state.core.sync.take_server(&id).map_err(err)?;
    state.refresh_ui();
    Ok(())
}

// --------------------------------------------------------------- окно звонка

#[tauri::command]
pub fn rings(state: State<'_, AppState>) -> R<RingsView> {
    Ok(state.ringer.view())
}

#[tauri::command]
pub fn ring_done(state: State<'_, AppState>, id: String) -> R<()> {
    state.ringer.done(&id);
    Ok(())
}

#[tauri::command]
pub fn ring_snooze(state: State<'_, AppState>, id: String, minutes: i32) -> R<()> {
    state.ringer.snooze(&id, minutes);
    Ok(())
}

#[tauri::command]
pub fn ring_open(state: State<'_, AppState>, id: String) -> R<()> {
    state.ringer.open(&id);
    Ok(())
}

#[tauri::command]
pub fn ring_dismiss(state: State<'_, AppState>, id: String) -> R<()> {
    state.ringer.dismiss(&id);
    Ok(())
}

#[tauri::command]
pub fn reminder_fit(state: State<'_, AppState>, height: f64) -> R<()> {
    state.ringer.fit(height);
    Ok(())
}

#[tauri::command]
pub async fn test_ring(state: State<'_, AppState>) -> R<()> {
    state.ringer.test();
    Ok(())
}

// ----------------------------------------------------------------- панель

#[tauri::command]
pub fn panel_hide(app: AppHandle) -> R<()> {
    panel::hide(&app);
    Ok(())
}

#[tauri::command]
pub fn panel_pin(state: State<'_, AppState>, pinned: bool) -> R<bool> {
    state.panel.pinned.store(pinned, Ordering::SeqCst);
    state.refresh_ui();
    Ok(pinned)
}

/// Человек щёлкнул или начал печатать в панели — она больше не прячется от ухода мыши.
#[tauri::command]
pub fn panel_touched(state: State<'_, AppState>) -> R<()> {
    state.panel.touched.store(true, Ordering::SeqCst);
    Ok(())
}

/// Экран сообщает свой язык — меню в трее переходит на него же.
#[tauri::command]
pub fn ui_language(app: AppHandle, state: State<'_, AppState>, lang: String) -> R<()> {
    let lang = if lang == "en" { "en" } else { "ru" };
    let mut current = state.ui_lang.lock().unwrap_or_else(|p| p.into_inner());
    if current.as_str() != lang {
        *current = lang.to_string();
        tray::relabel(&app, lang);
    }
    Ok(())
}

#[tauri::command]
pub fn quit(app: AppHandle) {
    app.exit(0);
}

/// Проверка, что горячая клавиша записана правильно, — до сохранения.
#[tauri::command]
pub fn hotkey_valid(app: AppHandle, hotkey: String) -> bool {
    hotkey.trim().is_empty() || app.global_shortcut().is_registered(hotkey.as_str()) || hotkey.parse::<tauri_plugin_global_shortcut::Shortcut>().is_ok()
}
