//! Главное окно: три колонки — виды и категории слева, список в центре,
//! карточка задачи справа. Закрытие только прячет его, приложение остаётся в
//! трее. Размер и место запоминаются.
//!
//! Системной полосы заголовка нет (0.5.1): её рисует само окно в цветах темы —
//! перетаскивание, двойной щелчок и кнопки свернуть / развернуть / закрыть идут
//! командами window_*. Края окна, тень, прилипание к краям экрана и Win+стрелки
//! остаются системными.

use std::sync::Mutex;

use serde::{Deserialize, Serialize};
use fmn_core::settings::Theme;
use tauri::window::Color;
use tauri::{AppHandle, Emitter, LogicalSize, Manager, WebviewUrl, WebviewWindow, WebviewWindowBuilder, WindowEvent};

use crate::state::AppState;

pub const LABEL: &str = "main";
const KV_GEOMETRY: &str = "main_window";
const DEFAULT_SIZE: (f64, f64) = (1120.0, 720.0);
const MIN_SIZE: (f64, f64) = (860.0, 540.0);

/// Какую запись показать, когда окно откроется. Только что созданное окно ещё
/// не слушает события — оно забирает это само, как загрузится.
static PENDING: Mutex<Option<String>> = Mutex::new(None);

/// Забрать запись, которую просили показать.
pub fn take_pending() -> Option<String> {
    PENDING.lock().unwrap_or_else(|p| p.into_inner()).take()
}

#[derive(Clone, Copy, Debug, Serialize, Deserialize)]
struct Geometry {
    x: f64,
    y: f64,
    width: f64,
    height: f64,
    maximized: bool,
}

fn load(app: &AppHandle) -> Option<Geometry> {
    let text = app.state::<AppState>().core.store.kv_get(KV_GEOMETRY).ok().flatten()?;
    let g: Geometry = serde_json::from_str(&text).ok()?;
    // Окно должно попасть хотя бы частью на один из нынешних мониторов: монитор могли отключить.
    let visible = app.available_monitors().ok()?.iter().any(|m| {
        let scale = m.scale_factor();
        let (mx, my) = (f64::from(m.position().x) / scale, f64::from(m.position().y) / scale);
        let (mw, mh) = (f64::from(m.size().width) / scale, f64::from(m.size().height) / scale);
        g.x + 80.0 < mx + mw && g.x + g.width - 80.0 > mx && g.y + 20.0 < my + mh && g.y + 40.0 > my
    });
    (visible && g.width >= MIN_SIZE.0 && g.height >= MIN_SIZE.1).then_some(g)
}

fn save(app: &AppHandle, w: &WebviewWindow) {
    let Ok(scale) = w.scale_factor() else { return };
    let maximized = w.is_maximized().unwrap_or(false);
    if maximized {
        // Размер развёрнутого окна не нужен — помним прежний, и что было развёрнуто.
        if let Some(mut g) = load(app) {
            g.maximized = true;
            let _ = app.state::<AppState>().core.store.kv_set(KV_GEOMETRY, &serde_json::to_string(&g).unwrap_or_default());
        }
        return;
    }
    let (Ok(pos), Ok(size)) = (w.outer_position(), w.inner_size()) else { return };
    let g = Geometry {
        x: f64::from(pos.x) / scale,
        y: f64::from(pos.y) / scale,
        width: f64::from(size.width) / scale,
        height: f64::from(size.height) / scale,
        maximized: false,
    };
    let _ = app.state::<AppState>().core.store.kv_set(KV_GEOMETRY, &serde_json::to_string(&g).unwrap_or_default());
}

/// Наименьший размер окна с масштабом программы: при 150 % колонкам нужно в полтора
/// раза больше места. Но не больше рабочей области экрана, на котором окно.
fn min_size(app: &AppHandle, w: Option<&WebviewWindow>) -> (f64, f64) {
    let zoom = crate::zoom::factor(app);
    let (mut width, mut height) = (MIN_SIZE.0 * zoom, MIN_SIZE.1 * zoom);
    let monitor = w.and_then(|w| w.current_monitor().ok().flatten()).or_else(|| app.primary_monitor().ok().flatten());
    if let Some(m) = monitor {
        let scale = m.scale_factor();
        width = width.min(f64::from(m.work_area().size.width) / scale);
        height = height.min(f64::from(m.work_area().size.height) / scale);
    }
    (width, height)
}

/// Масштаб программы сменился: окну — тот же масштаб и новый наименьший размер.
pub fn refit(app: &AppHandle) {
    let Some(w) = app.get_webview_window(LABEL) else { return };
    let (width, height) = min_size(app, Some(&w));
    let _ = w.set_min_size(Some(LogicalSize::new(width, height)));
}

/// Цвет окна до отрисовки страницы — как у темы, чтобы тёмное окно не мелькало белым.
fn background(app: &AppHandle) -> Color {
    let settings = app.state::<AppState>().core.settings.get();
    let dark = match settings.theme {
        Theme::Dark => true,
        Theme::Light => false,
        Theme::System => app
            .get_webview_window(crate::panel::LABEL)
            .and_then(|w| w.theme().ok())
            .is_some_and(|t| t == tauri::Theme::Dark),
    };
    let (r, g, b) = if dark { settings.dark_theme.paper() } else { settings.light_theme.paper() };
    Color(r, g, b, 0xFF)
}

/// Крестик своей полосы заголовка и Alt+F4: окно прячется, размер и место запоминаются.
pub fn hide(app: &AppHandle, w: &WebviewWindow) {
    save(app, w);
    let _ = w.hide();
}

/// Открыть главное окно (или вывести вперёд уже открытое). `item` — сразу показать эту запись.
pub fn open(app: &AppHandle, item: Option<String>) {
    if item.is_some() {
        *PENDING.lock().unwrap_or_else(|p| p.into_inner()) = item.clone();
    }
    if let Some(w) = app.get_webview_window(LABEL) {
        let _ = w.show();
        let _ = w.unminimize();
        let _ = w.set_focus();
        let _ = w.emit("main-shown", &item);
        return;
    }
    let geometry = load(app);
    let (min_width, min_height) = min_size(app, None);
    let mut builder = WebviewWindowBuilder::new(app, LABEL, WebviewUrl::App("main.html".into()))
        .title("forgetmenot")
        .min_inner_size(min_width, min_height)
        .resizable(true)
        // Полосу заголовка рисует само окно; тень и края для изменения размера — системные.
        .decorations(false)
        .shadow(true)
        .background_color(background(app))
        .visible(false);
    builder = match geometry {
        Some(g) => builder.inner_size(g.width, g.height).position(g.x, g.y),
        None => builder.inner_size(DEFAULT_SIZE.0, DEFAULT_SIZE.1).center(),
    };
    let w = match builder.build() {
        Ok(w) => w,
        Err(e) => {
            log::error!("главное окно не открылось: {e}");
            return;
        }
    };
    let _ = w.set_zoom(crate::zoom::factor(app));
    if geometry.is_some_and(|g| g.maximized) {
        let _ = w.maximize();
    }
    let _ = w.show();
    let _ = w.set_focus();

    let handle = app.clone();
    let window = w.clone();
    w.on_window_event(move |event| match event {
        WindowEvent::CloseRequested { api, .. } => {
            // Закрытие прячет окно: следующее открытие — мгновенное, со всем, что было выбрано.
            api.prevent_close();
            hide(&handle, &window);
        }
        WindowEvent::Resized(_) => {
            // Своя кнопка «развернуть» меняет вид на «восстановить» и обратно.
            let _ = window.emit("window-maximized", window.is_maximized().unwrap_or(false));
        }
        WindowEvent::DragDrop(drop) => crate::on_drag_drop(&handle, LABEL, drop),
        _ => {}
    });
}
