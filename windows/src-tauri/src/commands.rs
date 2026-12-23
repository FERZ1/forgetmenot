//! Команды экрана. Экран сам в сеть не ходит и к файлам не обращается:
//! всё — через эти команды.

use std::path::{Path, PathBuf};
use std::sync::atomic::Ordering;

use fmn_core::api::normalize_server;
use fmn_core::files::{self, FileError};
use fmn_core::model::{Category, ChecklistEntry, Content, Item, Money, Priority, Status};
use fmn_core::protocol::{
    AiProviderChange, AiState, AiTestResult, FeedState, ImportResult, RemoteDevice, TelegramSettings, TelegramState,
};
use fmn_core::reminders;
use fmn_core::repo::{AttachError, CategoryError};
use fmn_core::settings::{Settings, SoundMode};
use fmn_core::sync::{FetchError, SyncStatus};
use fmn_core::time::now_ms;
use tauri::{AppHandle, Manager, State, WebviewWindow};
use tauri_plugin_autostart::ManagerExt as _;
use tauri_plugin_dialog::DialogExt as _;
use tauri_plugin_global_shortcut::GlobalShortcutExt as _;

use crate::main_window;
use crate::panel;
use crate::platform;
use crate::ring::RingsView;
use crate::state::{self, AppState, Snapshot};
use crate::tray;
use crate::zoom;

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
    content: Option<Content>,
) -> R<Item> {
    if title.trim().is_empty() {
        return Err("пустой заголовок".into());
    }
    let content = content.unwrap_or_default();
    state.core.repo.create(&title, &body, deadline_at, priority, &reminders, &content, now_ms()).map_err(err)
}

// ------------------------------------------------------------------ категории

fn category_error(e: CategoryError) -> String {
    match e {
        CategoryError::NameTaken => "taken".into(),
        CategoryError::EmptyName => "empty".into(),
        CategoryError::Store(e) => e.to_string(),
    }
}

#[tauri::command]
pub fn category_create(state: State<'_, AppState>, name: String, color: String) -> R<Category> {
    state.core.repo.create_category(&name, &color).map_err(category_error)
}

#[tauri::command]
pub fn category_update(state: State<'_, AppState>, category: Category) -> R<()> {
    state.core.repo.update_category(&category).map_err(category_error)
}

#[tauri::command]
pub fn category_delete(state: State<'_, AppState>, id: String) -> R<()> {
    state.core.repo.delete_category(&id).map_err(err)
}

#[tauri::command]
pub fn category_reorder(state: State<'_, AppState>, ids: Vec<String>) -> R<()> {
    state.core.repo.reorder_categories(&ids).map_err(err)
}

// ------------------------------------------------------------------- чек-лист

#[tauri::command]
pub fn check_add(state: State<'_, AppState>, id: String, text: String) -> R<Option<ChecklistEntry>> {
    state.core.repo.check_add(&id, &text).map_err(err)
}

#[tauri::command]
pub fn check_set(state: State<'_, AppState>, id: String, entry_id: String, text: Option<String>, done: Option<bool>) -> R<()> {
    state.core.repo.check_set(&id, &entry_id, text.as_deref(), done).map_err(err)
}

#[tauri::command]
pub fn check_remove(state: State<'_, AppState>, id: String, entry_id: String) -> R<()> {
    state.core.repo.check_remove(&id, &entry_id).map_err(err)
}

#[tauri::command]
pub fn check_move(state: State<'_, AppState>, id: String, entry_id: String, index: usize) -> R<()> {
    state.core.repo.check_move(&id, &entry_id, index).map_err(err)
}

// ------------------------------------------------------------------- вложения

fn attach_error(e: AttachError) -> String {
    match e {
        AttachError::TooMany => "tooMany".into(),
        AttachError::File(FileError::TooLarge) => "tooLarge".into(),
        AttachError::File(FileError::Empty) => "empty".into(),
        AttachError::NoItem => "noItem".into(),
        other => other.to_string(),
    }
}

/// Прикрепить файлы по путям — только из системного окна выбора или
/// брошенные в окно мышью: пути приходят от системы, а не от экрана.
fn attach_paths(state: &AppState, id: &str, paths: &[PathBuf]) -> R<usize> {
    let mut attached = 0;
    let mut first_error = None;
    for path in paths {
        if !path.is_file() {
            continue;
        }
        match state.core.repo.attach(id, path) {
            Ok(_) => attached += 1,
            Err(e) => {
                first_error.get_or_insert_with(|| attach_error(e));
            }
        }
    }
    match (attached, first_error) {
        (0, Some(e)) => Err(e),
        (n, _) => Ok(n),
    }
}

#[tauri::command]
pub async fn attach_pick(app: AppHandle, state: State<'_, AppState>, id: String) -> R<usize> {
    state.panel.dialog.store(true, Ordering::SeqCst);
    let dialog = app.dialog().clone();
    let picked = tauri::async_runtime::spawn_blocking(move || dialog.file().blocking_pick_files()).await;
    state.panel.dialog.store(false, Ordering::SeqCst);
    let paths: Vec<PathBuf> = picked
        .ok()
        .flatten()
        .unwrap_or_default()
        .into_iter()
        .filter_map(|p| p.into_path().ok())
        .collect();
    if paths.is_empty() {
        return Ok(0);
    }
    let attached = attach_paths(&state, &id, &paths)?;
    state.refresh_ui();
    Ok(attached)
}

/// Прикрепить файлы, только что брошенные мышью в окно.
#[tauri::command]
pub fn attach_dropped(state: State<'_, AppState>, id: String) -> R<usize> {
    let paths = std::mem::take(&mut *state.dropped.lock().unwrap_or_else(|p| p.into_inner()));
    let attached = attach_paths(&state, &id, &paths)?;
    state.refresh_ui();
    Ok(attached)
}

#[tauri::command]
pub fn drop_clear(state: State<'_, AppState>) {
    state.dropped.lock().unwrap_or_else(|p| p.into_inner()).clear();
}

#[tauri::command]
pub fn attach_remove(state: State<'_, AppState>, id: String, attachment_id: String) -> R<()> {
    state.core.repo.detach(&id, &attachment_id).map_err(err)?;
    state.refresh_ui();
    Ok(())
}

fn fetch_error(e: FetchError) -> String {
    match e {
        FetchError::NotUploaded => "notUploaded".into(),
        FetchError::NotSignedIn => "notSignedIn".into(),
        FetchError::Offline => "offline".into(),
        FetchError::Damaged => "damaged".into(),
        FetchError::Unknown => "unknown".into(),
        FetchError::Other(e) => e,
    }
}

fn attachment(state: &AppState, id: &str, attachment_id: &str) -> R<fmn_core::model::Attachment> {
    state
        .core
        .repo
        .get(id)
        .map_err(err)?
        .and_then(|i| i.content.attachments.into_iter().find(|a| a.id == attachment_id))
        .ok_or_else(|| "unknown".to_string())
}

/// Открыть вложение программой по умолчанию. Файл кладётся под своим именем в
/// папку для открытия: у копии в папке вложений имени нет, только id.
/// Программы и сценарии не запускаются — Проводник показывает их в папке.
#[tauri::command]
pub async fn attach_open(app: AppHandle, state: State<'_, AppState>, id: String, attachment_id: String) -> R<String> {
    let meta = attachment(&state, &id, &attachment_id)?;
    let source = state.core.sync.fetch_attachment(&id, &attachment_id).await.map_err(fetch_error)?;
    state.refresh_ui();
    let dir = app.path().app_cache_dir().map_err(err)?.join("open").join(&attachment_id);
    std::fs::create_dir_all(&dir).map_err(err)?;
    let target = dir.join(files::clean_file_name(&meta.name));
    std::fs::copy(&source, &target).map_err(err)?;
    if files::is_executable(&meta.name) {
        platform::reveal(&target)?;
        return Ok("revealed".into());
    }
    platform::open(target.as_os_str())?;
    Ok("opened".into())
}

/// Сохранить вложение туда, куда скажет человек.
#[tauri::command]
pub async fn attach_save(app: AppHandle, state: State<'_, AppState>, id: String, attachment_id: String) -> R<bool> {
    let meta = attachment(&state, &id, &attachment_id)?;
    let source = state.core.sync.fetch_attachment(&id, &attachment_id).await.map_err(fetch_error)?;
    state.refresh_ui();
    state.panel.dialog.store(true, Ordering::SeqCst);
    let dialog = app.dialog().clone();
    let name = files::clean_file_name(&meta.name);
    let picked = tauri::async_runtime::spawn_blocking(move || dialog.file().set_file_name(name).blocking_save_file()).await;
    state.panel.dialog.store(false, Ordering::SeqCst);
    let Some(target) = picked.ok().flatten().and_then(|p| p.into_path().ok()) else { return Ok(false) };
    std::fs::copy(&source, &target).map_err(err)?;
    Ok(true)
}

/// Ссылка из текста задачи — в браузере. Только веб-адреса и почта.
/// `async`, чтобы запуск браузера не держал окна программы (см. `platform::open`).
#[tauri::command]
pub async fn open_url(url: String) -> R<()> {
    let parsed = tauri::Url::parse(url.trim()).map_err(|_| "badUrl".to_string())?;
    if !matches!(parsed.scheme(), "http" | "https" | "mailto") {
        return Err("badUrl".into());
    }
    platform::open(std::ffi::OsStr::new(parsed.as_str()))
}

// ------------------------------------------------------------ своё окно

/// Своя полоса заголовка главного окна: перетаскивание (и двойной щелчок),
/// свернуть, развернуть, закрыть. Команды асинхронные: окно меняется не изнутри
/// обработчика WebView2 (см. main_open).
#[tauri::command]
pub async fn window_start_drag(window: WebviewWindow) -> R<()> {
    window.start_dragging().map_err(err)
}

#[tauri::command]
pub async fn window_minimize(window: WebviewWindow) -> R<()> {
    window.minimize().map_err(err)
}

#[tauri::command]
pub async fn window_toggle_maximize(window: WebviewWindow) -> R<bool> {
    let maximized = window.is_maximized().unwrap_or(false);
    if maximized { window.unmaximize() } else { window.maximize() }.map_err(err)?;
    Ok(!maximized)
}

#[tauri::command]
pub async fn window_maximized(window: WebviewWindow) -> R<bool> {
    Ok(window.is_maximized().unwrap_or(false))
}

/// Крестик: главное окно прячется (программа остаётся в трее), как и по Alt+F4.
#[tauri::command]
pub async fn window_close(app: AppHandle, window: WebviewWindow) -> R<()> {
    if window.label() == main_window::LABEL {
        main_window::hide(&app, &window);
    } else {
        window.hide().map_err(err)?;
    }
    Ok(())
}

/// Главное окно — из меню панели.
///
/// Обязательно `async` и в отдельном потоке. Обычная команда выполняется прямо
/// внутри обработчика WebView2, и новое окно, созданное там, на Windows зависает
/// навсегда: WebView2 не сообщает «окно готово», пока текущий обработчик не
/// закончится (известная проблема Tauri и wry). Из отдельного потока окно
/// создаёт общий цикл событий. Панель прячется после — когда окно уже на экране.
#[tauri::command]
pub async fn main_open(app: AppHandle, item: Option<String>) -> R<()> {
    tauri::async_runtime::spawn_blocking(move || {
        main_window::open(&app, item);
        panel::hide(&app);
    })
    .await
    .map_err(err)
}

/// Следующие разы повторяющихся задач — для календаря (ближайший раз — сам срок записи).
#[derive(serde::Serialize)]
#[serde(rename_all = "camelCase")]
pub struct RepeatTime {
    item_id: String,
    at: i64,
}

#[tauri::command]
pub fn calendar_repeats(state: State<'_, AppState>, from: i64, to: i64) -> R<Vec<RepeatTime>> {
    // Больше года вперёд календарь не показывает: защита от случайного огромного диапазона.
    let to = to.min(from + 400 * fmn_core::time::DAY);
    let times = state.core.repo.repeat_occurrences(from, to).map_err(err)?;
    Ok(times.into_iter().map(|(item_id, at)| RepeatTime { item_id, at }).collect())
}

// ------------------------------------------------------------ лента календаря

#[tauri::command]
pub async fn feed_state(state: State<'_, AppState>) -> R<FeedState> {
    state.core.sync.feed_state().await.map_err(|e| e.to_string())
}

/// Включить ленту или выдать новую ссылку взамен старой. Ссылка — только в этом ответе.
#[tauri::command]
pub async fn feed_create(state: State<'_, AppState>) -> R<String> {
    state.core.sync.feed_create().await.map_err(|e| e.to_string())
}

#[tauri::command]
pub async fn feed_delete(state: State<'_, AppState>) -> R<()> {
    state.core.sync.feed_delete().await.map_err(|e| e.to_string())
}

// ------------------------------------------------------------------ Telegram

#[tauri::command]
pub async fn telegram_state(state: State<'_, AppState>) -> R<TelegramState> {
    state.core.sync.telegram_state().await.map_err(|e| e.to_string())
}

/// Получить одноразовую ссылку и открыть её: Telegram сам предложит нажать Start.
/// Ссылка возвращается и экрану — если браузер не открылся, её можно скопировать.
#[tauri::command]
pub async fn telegram_connect(state: State<'_, AppState>) -> R<String> {
    let url = state.core.sync.telegram_link().await.map_err(|e| e.to_string())?;
    let _ = platform::open(std::ffi::OsStr::new(&url));
    Ok(url)
}

#[tauri::command]
pub async fn telegram_disconnect(state: State<'_, AppState>) -> R<()> {
    state.core.sync.telegram_unlink().await.map_err(|e| e.to_string())
}

#[tauri::command]
pub async fn telegram_settings(state: State<'_, AppState>, settings: TelegramSettings) -> R<TelegramState> {
    if !valid_clock(&settings.summary_at) {
        return Err("badTime".into());
    }
    state.core.sync.telegram_settings(&settings).await.map_err(|e| e.to_string())
}

// ------------------------------------------------------------------ ИИ (этап 7)

/// Включён ли ИИ на сервере для этого пользователя и какие провайдеры настроены.
#[tauri::command]
pub async fn ai_state(state: State<'_, AppState>) -> R<AiState> {
    state.core.sync.ai_state().await.map_err(|e| e.to_string())
}

/// Настроить провайдера: адрес и модель, ключ — один раз (назад он не приходит).
#[tauri::command]
pub async fn ai_provider(state: State<'_, AppState>, provider: String, change: AiProviderChange) -> R<AiState> {
    state.core.sync.ai_provider(&provider, &change).await.map_err(|e| e.to_string())
}

#[tauri::command]
pub async fn ai_default(state: State<'_, AppState>, provider: String) -> R<AiState> {
    state.core.sync.ai_default(&provider).await.map_err(|e| e.to_string())
}

// -------------------------------------------------- обновление по кнопке (0.9.0)

/// «Проверить обновления»: есть ли на сервере версия новее.
#[tauri::command]
pub async fn update_check(app: AppHandle) -> R<crate::update::UpdateDto> {
    Ok(crate::update::check(&app, true).await)
}

/// «Установить»: скачать, проверить подпись, поставить и перезапустить программу.
#[tauri::command]
pub async fn update_install(app: AppHandle) -> R<()> {
    crate::update::install(&app).await
}

/// «Проверить»: сервер спрашивает модель одним словом — без данных пользователя.
#[tauri::command]
pub async fn ai_test(state: State<'_, AppState>, provider: String) -> R<AiTestResult> {
    state.core.sync.ai_test(&provider).await.map_err(|e| e.to_string())
}

/// «Спросить ещё раз» — тот же запрос заново; уходит на сервер с обычным обменом.
#[tauri::command]
pub fn ai_ask_again(state: State<'_, AppState>, id: String) -> R<bool> {
    Ok(state.core.repo.ai_ask_again(&id, now_ms()).map_err(err)?.is_some())
}

/// «ЧЧ:ММ» — время сводки.
fn valid_clock(text: &str) -> bool {
    let Some((h, m)) = text.split_once(':') else { return false };
    h.len() == 2 && m.len() == 2 && h.parse::<u8>().is_ok_and(|h| h < 24) && m.parse::<u8>().is_ok_and(|m| m < 60)
}

/// Перенос из платёжного бота: системное окно выбора двух CSV из его /export
/// (payments-… и expenses-…), записи заводит сервер. Файлы различаются по
/// первой строке, порядок выбора не важен.
#[tauri::command]
pub async fn import_payments_bot(app: AppHandle, state: State<'_, AppState>) -> R<Option<ImportResult>> {
    state.panel.dialog.store(true, Ordering::SeqCst);
    let dialog = app.dialog().clone();
    let picked = tauri::async_runtime::spawn_blocking(move || {
        dialog.file().add_filter("CSV", &["csv"]).blocking_pick_files()
    })
    .await;
    state.panel.dialog.store(false, Ordering::SeqCst);
    let paths: Vec<PathBuf> =
        picked.ok().flatten().unwrap_or_default().into_iter().filter_map(|p| p.into_path().ok()).collect();
    if paths.is_empty() {
        return Ok(None);
    }
    let (payments, expenses) = bot_files(&paths)?;
    let result = state.core.sync.import_payments_bot(&payments, &expenses).await.map_err(|e| e.to_string())?;
    state.refresh_ui();
    Ok(Some(result))
}

/// Какой из выбранных файлов — платежи, а какой — траты (по заголовку бота).
fn bot_files(paths: &[PathBuf]) -> R<(String, String)> {
    const LIMIT: u64 = 900_000;
    let (mut payments, mut expenses) = (None, None);
    for path in paths {
        if std::fs::metadata(path).map(|m| m.len()).unwrap_or(u64::MAX) > LIMIT {
            return Err("importTooBig".into());
        }
        let text = std::fs::read_to_string(path).map_err(|_| "importUnreadable".to_string())?;
        let header = text.trim_start_matches('\u{feff}').lines().next().unwrap_or_default().to_string();
        if header.contains("дата платежа") {
            payments = Some(text);
        } else if header.contains(";тип") {
            expenses = Some(text);
        }
    }
    match (payments, expenses) {
        (Some(p), Some(e)) => Ok((p, e)),
        _ => Err("importNeedBoth".into()),
    }
}

/// Главное окно загрузилось или его вывели вперёд: какую запись показать.
#[tauri::command]
pub fn main_intent() -> Option<String> {
    main_window::take_pending()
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
pub fn mark_done(state: State<'_, AppState>, id: String) -> R<Option<Done>> {
    Ok(state.core.repo.complete(&id, now_ms()).map_err(err)?.map(|c| Done {
        // Повторяющаяся задача не закрылась, а переехала: экран скажет, куда.
        next: if c.after.is_open() { c.after.deadline_at } else { None },
        paid: c.before.has_money(),
        expense: c.expense,
        before: c.before,
    }))
}

/// «Готово»: прежняя версия — для «Отменить», новый срок, если задача
/// повторяется, и записанная трата, если это был повторяющийся платёж.
#[derive(serde::Serialize)]
pub struct Done {
    before: Item,
    next: Option<i64>,
    paid: bool,
    expense: Option<String>,
}

/// «Отменить» после «Готово»: запись — как была, трата — удалена.
#[tauri::command]
pub fn undo_done(state: State<'_, AppState>, before: Item, expense: Option<String>) -> R<()> {
    state.core.repo.undo_complete(&before, expense.as_deref(), now_ms()).map_err(err)
}

/// Трата — уже потраченное: выполненная запись с суммой на этот день.
#[tauri::command]
pub fn record_expense(
    state: State<'_, AppState>,
    title: String,
    money: Money,
    spent_at: i64,
    category_ids: Vec<String>,
) -> R<Item> {
    state.core.repo.record_expense(&title, &money, spent_at, &category_ids, now_ms()).map_err(err)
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

/// Закрепить наверху списков или открепить (0.10.0).
#[tauri::command]
pub fn set_pinned(state: State<'_, AppState>, id: String, pinned: bool) -> R<()> {
    state.core.repo.set_pinned(&id, pinned, now_ms()).map_err(err)?;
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
    if next.zoom != previous.zoom {
        // Окна меняются не изнутри обработчика WebView2 (см. main_open).
        let handle = app.clone();
        tauri::async_runtime::spawn(async move { zoom::apply(&handle) });
    }
    state.refresh_ui();
    Ok(next)
}

/// Масштаб программы: Ctrl+колесо, Ctrl+плюс/минус/0 и настройка (проценты).
#[tauri::command]
pub async fn set_zoom(app: AppHandle, state: State<'_, AppState>, zoom: u32) -> R<u32> {
    let (before, next) = state.core.settings.update(|s| s.zoom = zoom);
    if next.zoom != before.zoom {
        zoom::apply(&app);
        state.refresh_ui();
    }
    Ok(next.zoom)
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

/// Логин для регистрации — те же правила, что у сервера (server/fmn/api/auth.py, LOGIN_RE):
/// латиница, цифры, точка, дефис, подчёркивание, 3–32 символа, первый — буква или цифра.
fn valid_new_login(login: &str) -> bool {
    let mut chars = login.chars();
    let first_ok = chars.next().is_some_and(|c| c.is_ascii_alphanumeric());
    first_ok
        && (3..=32).contains(&login.chars().count())
        && login.chars().all(|c| c.is_ascii_alphanumeric() || matches!(c, '.' | '_' | '-'))
}

/// Регистрация из приложения: новый пользователь на сервере и сразу вход.
/// Пароль — от 12 символов (как требует сервер); сбросить его можно только на сервере.
#[tauri::command]
pub async fn sign_up(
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
    if !valid_new_login(&login) {
        return Err("badLogin".into());
    }
    if password.chars().count() < 12 {
        return Err("shortPassword".into());
    }
    let name: String = device_name.trim().chars().take(100).collect();
    let name = if name.is_empty() { state::default_device_name() } else { name };
    let result = state.core.sync.sign_up(&server, &login, &password, &name).await;
    state.refresh_ui();
    result.map_err(|problem| serde_json::to_value(problem).ok().and_then(|v| v.as_str().map(String::from)).unwrap_or_default())
}

/// «Пока без сервера» на стартовом экране: дальше он не показывается.
#[tauri::command]
pub fn welcome_skip(state: State<'_, AppState>) -> R<()> {
    state.core.account.skip_welcome();
    state.refresh_ui();
    Ok(())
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

#[cfg(test)]
mod tests {
    use super::valid_new_login;

    /// Те же случаи, что у сервера (server/tests/integration/test_register.py).
    #[test]
    fn new_login_rules_match_server() {
        for good in ["abc", "ColdPipa", "a.b-c_d", "x1", "1user"].iter().filter(|l| l.len() >= 3) {
            assert!(valid_new_login(good), "{good}");
        }
        for bad in ["ab", "имя-по-русски", "с пробелом", ".точка", &"a".repeat(33), "a/b", "-dash"] {
            assert!(!valid_new_login(bad), "{bad}");
        }
        assert!(valid_new_login(&"a".repeat(32)));
    }
}
