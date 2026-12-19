//! Главное окно: три колонки — виды и категории слева, список в центре,
//! карточка задачи справа. Обычное окно Windows с рамкой; закрытие только
//! прячет его, приложение остаётся в трее. Размер и место запоминаются.

use std::sync::Mutex;

use serde::{Deserialize, Serialize};
use tauri::{AppHandle, Emitter, Manager, WebviewUrl, WebviewWindow, WebviewWindowBuilder, WindowEvent};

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
    let mut builder = WebviewWindowBuilder::new(app, LABEL, WebviewUrl::App("main.html".into()))
        .title("forgetmenot")
        .min_inner_size(MIN_SIZE.0, MIN_SIZE.1)
        .resizable(true)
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
            save(&handle, &window);
            let _ = window.hide();
        }
        WindowEvent::DragDrop(drop) => crate::on_drag_drop(&handle, LABEL, drop),
        _ => {}
    });
}
