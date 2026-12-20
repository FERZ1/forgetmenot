//! Выдвижная панель у правого края экрана: открывается горячей клавишей,
//! из трея и мышью, подведённой к краю; прячется, когда уходит фокус.

use std::sync::atomic::Ordering;
use std::time::{Duration, Instant};

use serde::Serialize;
use tauri::{AppHandle, Emitter, Manager, Monitor, PhysicalPosition, PhysicalSize, WebviewWindow, WindowEvent};

use crate::platform;
use crate::state::AppState;

pub const LABEL: &str = "panel";
/// Ширина панели в логических пикселях — как у телефона, только чуть просторнее.
const WIDTH: f64 = 420.0;
/// Мышь должна задержаться у края, а не пролететь мимо.
const EDGE_DWELL: Duration = Duration::from_millis(250);
/// У углов край не срабатывает: там «закрыть» развёрнутого окна и «свернуть всё».
const EDGE_CORNER_MARGIN: f64 = 120.0;
/// Открытую мышью и нетронутую панель прячем, если мышь ушла с неё.
const LEAVE_HIDE: Duration = Duration::from_millis(700);
const POLL: Duration = Duration::from_millis(60);
/// Список экранов перечитывается раз в две секунды: мониторы подключают нечасто.
const SCREENS_REFRESH: Duration = Duration::from_secs(2);

/// Зачем открыли панель.
#[derive(Clone, Debug, PartialEq, Serialize)]
#[serde(tag = "kind", rename_all = "camelCase")]
pub enum Intent {
    None,
    QuickAdd,
    Item { id: String },
    Settings,
}

fn window(app: &AppHandle) -> Option<WebviewWindow> {
    app.get_webview_window(LABEL)
}

/// Монитор, на котором сейчас мышь, — там человек и смотрит.
pub fn cursor_monitor(app: &AppHandle) -> Option<Monitor> {
    let cursor = app.cursor_position().ok()?;
    app.monitor_from_point(cursor.x, cursor.y).ok().flatten().or_else(|| app.primary_monitor().ok().flatten())
}

fn place(w: &WebviewWindow, monitor: &Monitor, zoom: f64) {
    let area = monitor.work_area();
    let scale = monitor.scale_factor();
    // С масштабом программы панель шире: в ней то же содержимое, только крупнее.
    let width = ((WIDTH * zoom * scale).round() as u32).min(area.size.width);
    let x = area.position.x + area.size.width as i32 - width as i32;
    let _ = w.set_position(PhysicalPosition::new(x, area.position.y));
    let _ = w.set_size(PhysicalSize::new(width, area.size.height));
}

pub fn show(app: &AppHandle, intent: Intent, by_edge: bool) {
    let Some(w) = window(app) else { return };
    if let Some(monitor) = cursor_monitor(app) {
        place(&w, &monitor, crate::zoom::factor(app));
    }
    let state = app.state::<AppState>();
    state.panel.mark_shown(by_edge);
    let _ = w.show();
    let _ = w.unminimize();
    let _ = w.set_focus();
    let _ = w.emit("panel-shown", &intent);
    // Открыли панель — заодно забрать свежее с других устройств.
    if state.panel.take_sync_turn() {
        state.core.sync.request_sync(Some(0));
    }
}

/// Масштаб сменился, пока панель открыта: та же сторона экрана, новая ширина.
pub fn refit(app: &AppHandle) {
    let Some(w) = window(app) else { return };
    if !app.state::<AppState>().panel.is_visible() {
        return;
    }
    if let Some(monitor) = w.current_monitor().ok().flatten().or_else(|| cursor_monitor(app)) {
        place(&w, &monitor, crate::zoom::factor(app));
    }
}

pub fn hide(app: &AppHandle) {
    let Some(w) = window(app) else { return };
    let _ = w.hide();
    app.state::<AppState>().panel.mark_hidden();
}

/// Щелчок по значку в трее и горячая клавиша: открыть или спрятать.
pub fn toggle(app: &AppHandle, intent: Intent) {
    let state = app.state::<AppState>();
    if state.panel.is_visible() {
        hide(app);
    } else if state.panel.since_hidden() < 350 {
        // Панель только что спряталась, потому что фокус ушёл на этот самый щелчок по трею.
    } else {
        show(app, intent, false);
    }
}

/// Панель прячется, когда фокус уходит в другое окно, — если её не закрепили.
pub fn install_blur_hide(app: &AppHandle) {
    let Some(w) = window(app) else { return };
    let handle = app.clone();
    w.on_window_event(move |event| match event {
        WindowEvent::Focused(false) => {
            let state = handle.state::<AppState>();
            let p = &state.panel;
            if p.is_visible()
                && !p.pinned.load(Ordering::SeqCst)
                && !p.dialog.load(Ordering::SeqCst)
                && p.since_shown() > 400
            {
                hide(&handle);
            }
        }
        WindowEvent::DragDrop(drop) => crate::on_drag_drop(&handle, LABEL, drop),
        _ => {}
    });
}

/// Мышь у правого края экрана: панель выезжает, если мышь задержалась
/// у края, кнопки не нажаты и не идёт полноэкранное приложение.
pub fn spawn_edge_watcher(app: AppHandle) {
    std::thread::Builder::new()
        .name("forgetmenot-edge".into())
        .spawn(move || {
            let mut dwell: Option<Instant> = None;
            let mut armed = true;
            let mut away: Option<Instant> = None;
            let mut screens: Vec<Screen> = Vec::new();
            let mut screens_at: Option<Instant> = None;
            loop {
                std::thread::sleep(POLL);
                let state = app.state::<AppState>();
                let cursor = match platform::cursor_position() {
                    Some((x, y)) => PhysicalPosition::new(x, y),
                    None => match app.cursor_position() {
                        Ok(c) => c,
                        Err(_) => continue,
                    },
                };

                if state.panel.is_visible() {
                    dwell = None;
                    away = watch_leave(&app, &state, cursor, away);
                    continue;
                }
                away = None;
                if !state.core.settings.get().hot_edge {
                    dwell = None;
                    continue;
                }
                if screens_at.is_none_or(|at| at.elapsed() >= SCREENS_REFRESH) || !screens.iter().any(|s| s.contains(cursor.x, cursor.y)) {
                    screens = Screen::all(&app);
                    screens_at = Some(Instant::now());
                }
                let at_edge = at_right_edge(&screens, cursor);
                if at_edge && armed && !platform::mouse_button_down() && !platform::fullscreen_app() {
                    match dwell {
                        None => dwell = Some(Instant::now()),
                        Some(since) if since.elapsed() >= EDGE_DWELL => {
                            dwell = None;
                            armed = false;
                            let handle = app.clone();
                            let _ = app.run_on_main_thread(move || show(&handle, Intent::None, true));
                        }
                        Some(_) => {}
                    }
                } else {
                    dwell = None;
                    if !at_edge {
                        // Чтобы панель выехала снова, мышь должна сначала отойти от края.
                        armed = true;
                    }
                }
            }
        })
        .expect("поток края экрана запускается");
}

/// Экран в физических пикселях.
#[derive(Clone, Copy, Debug, PartialEq)]
struct Screen {
    x: f64,
    y: f64,
    width: f64,
    height: f64,
    scale: f64,
}

impl Screen {
    fn all(app: &AppHandle) -> Vec<Screen> {
        app.available_monitors()
            .unwrap_or_default()
            .iter()
            .map(|m| Screen {
                x: f64::from(m.position().x),
                y: f64::from(m.position().y),
                width: f64::from(m.size().width),
                height: f64::from(m.size().height),
                scale: m.scale_factor(),
            })
            .collect()
    }

    fn contains(&self, x: f64, y: f64) -> bool {
        x >= self.x && x < self.x + self.width && y >= self.y && y < self.y + self.height
    }
}

fn at_right_edge(screens: &[Screen], cursor: PhysicalPosition<f64>) -> bool {
    let Some(screen) = screens.iter().find(|s| s.contains(cursor.x, cursor.y)) else { return false };
    let right = screen.x + screen.width;
    if cursor.x < right - 1.5 {
        return false;
    }
    // Справа есть ещё монитор — это не край, а переход на соседний экран.
    if screens.iter().any(|s| s.contains(right + 2.0, cursor.y)) {
        return false;
    }
    let margin = EDGE_CORNER_MARGIN * screen.scale;
    cursor.y > screen.y + margin && cursor.y < screen.y + screen.height - margin
}

/// Открытая мышью и нетронутая панель прячется, если мышь ушла с неё.
fn watch_leave(app: &AppHandle, state: &AppState, cursor: PhysicalPosition<f64>, away: Option<Instant>) -> Option<Instant> {
    let p = &state.panel;
    if !p.by_edge.load(Ordering::SeqCst) || p.touched.load(Ordering::SeqCst) || p.pinned.load(Ordering::SeqCst) {
        return None;
    }
    let w = window(app)?;
    let (Ok(pos), Ok(size)) = (w.outer_position(), w.outer_size()) else { return None };
    let slack = 8.0;
    let inside = cursor.x >= f64::from(pos.x) - slack
        && cursor.x <= f64::from(pos.x) + f64::from(size.width) + slack
        && cursor.y >= f64::from(pos.y) - slack
        && cursor.y <= f64::from(pos.y) + f64::from(size.height) + slack;
    if inside {
        return None;
    }
    let since = away.unwrap_or_else(Instant::now);
    if since.elapsed() >= LEAVE_HIDE {
        let handle = app.clone();
        let _ = app.run_on_main_thread(move || hide(&handle));
        return None;
    }
    Some(since)
}

#[cfg(test)]
mod tests {
    use super::*;

    fn screen(x: f64, width: f64, scale: f64) -> Screen {
        Screen { x, y: 0.0, width, height: 1440.0, scale }
    }

    #[test]
    fn right_edge_of_the_rightmost_screen_only() {
        let one = [screen(0.0, 2560.0, 1.25)];
        assert!(at_right_edge(&one, PhysicalPosition::new(2559.0, 700.0)));
        assert!(!at_right_edge(&one, PhysicalPosition::new(2550.0, 700.0)));
        // У углов — нет: там «закрыть» развёрнутого окна и «свернуть всё».
        assert!(!at_right_edge(&one, PhysicalPosition::new(2559.0, 100.0)));
        assert!(!at_right_edge(&one, PhysicalPosition::new(2559.0, 1400.0)));

        // Два монитора: правый край левого — переход на соседний экран.
        let two = [screen(0.0, 1920.0, 1.0), screen(1920.0, 2560.0, 1.25)];
        assert!(!at_right_edge(&two, PhysicalPosition::new(1919.0, 700.0)));
        assert!(at_right_edge(&two, PhysicalPosition::new(4479.0, 700.0)));
        assert!(!at_right_edge(&[], PhysicalPosition::new(10.0, 10.0)));
    }
}
