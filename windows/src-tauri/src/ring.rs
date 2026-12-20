//! Звонок на компьютере: окно в углу экрана поверх всех окон и звук.
//!
//! Окно не забирает фокус: человек, который в этот момент печатает, не
//! нажмёт «Сделал» случайным Enter. Карточки остаются на экране и после
//! того, как звук отзвенел, — пока на них не ответят здесь или на другом
//! устройстве. Ответ здесь гасит звонок на остальных устройствах.

use std::sync::atomic::{AtomicBool, Ordering};
use std::sync::{Arc, Mutex};
use std::time::Duration;

use fmn_core::alarms::DueFire;
use fmn_core::model::Priority;
use fmn_core::reminders::{self, FireKind};
use fmn_core::settings::{Corner, Language};
use fmn_core::time::now_ms;
use fmn_core::Core;
use serde::Serialize;
use tauri::window::Color;
use tauri::{AppHandle, Emitter, LogicalSize, Manager, Monitor, PhysicalPosition, WebviewUrl, WebviewWindowBuilder};

use crate::panel;
use crate::sound::{self, Audio};

pub const LABEL: &str = "reminder";
const WIDTH: f64 = 380.0;
const MARGIN: f64 = 12.0;
const ECHO_FIRST: Duration = Duration::from_secs(4);
const ECHO_WHILE_SOUNDING: Duration = Duration::from_secs(8);
const ECHO_AFTER: Duration = Duration::from_secs(60);

#[derive(Clone, Debug, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct Ring {
    pub id: String,
    pub item_id: String,
    pub title: String,
    pub deadline_at: Option<i64>,
    pub offset_min: i32,
    pub kind: FireKind,
    pub priority: Priority,
    /// Плановый момент срабатывания: по нему звонок гаснет на остальных устройствах.
    pub fired_at: i64,
    /// Тихие часы: окно без звука.
    pub silent: bool,
    pub sounding: bool,
    pub test: bool,
}

/// Что показывает окно звонка: карточки и язык подписей.
#[derive(Clone, Debug, Serialize)]
pub struct RingsView {
    pub rings: Vec<Ring>,
    pub language: Language,
}

pub struct Ringer {
    app: AppHandle,
    core: Arc<Core>,
    audio: Audio,
    rings: Mutex<Vec<Ring>>,
    playing: AtomicBool,
    height: Mutex<f64>,
}

impl Ringer {
    pub fn new(app: AppHandle, core: Arc<Core>) -> Arc<Ringer> {
        Arc::new(Ringer {
            app,
            core,
            audio: Audio::start(),
            rings: Mutex::new(Vec::new()),
            playing: AtomicBool::new(false),
            height: Mutex::new(180.0),
        })
    }

    fn lock(&self) -> std::sync::MutexGuard<'_, Vec<Ring>> {
        self.rings.lock().unwrap_or_else(|p| p.into_inner())
    }

    pub fn list(&self) -> Vec<Ring> {
        self.lock().clone()
    }

    pub fn view(&self) -> RingsView {
        RingsView { rings: self.list(), language: self.core.settings.get().language }
    }

    fn has(&self, ring_id: &str) -> bool {
        self.lock().iter().any(|r| r.id == ring_id)
    }

    fn sounding(&self, ring_id: &str) -> bool {
        self.lock().iter().any(|r| r.id == ring_id && r.sounding)
    }

    /// Сработал будильник задачи.
    pub fn fire(self: &Arc<Self>, due: DueFire) {
        if due.fire.kind == FireKind::Snooze {
            // Повтор прозвенел — отметка больше не нужна.
            let _ = self.core.repo.clear_snooze(&due.item.id);
        }
        let ring = Ring {
            id: uuid::Uuid::new_v4().to_string(),
            item_id: due.item.id.clone(),
            title: due.item.title.clone(),
            deadline_at: due.item.deadline_at,
            offset_min: due.fire.offset_min,
            kind: due.fire.kind,
            priority: due.item.priority,
            fired_at: due.fire.at,
            silent: due.fire.silent,
            sounding: !due.fire.silent,
            test: false,
        };
        self.add(ring);
    }

    /// Пробный звонок из настроек — та же мелодия, громкость и окно, что у настоящего.
    pub fn test(self: &Arc<Self>) {
        let now = now_ms();
        self.add(Ring {
            id: uuid::Uuid::new_v4().to_string(),
            item_id: "test".into(),
            title: String::new(),
            deadline_at: Some(now),
            offset_min: 0,
            kind: FireKind::Deadline,
            priority: Priority::Normal,
            fired_at: now,
            silent: false,
            sounding: true,
            test: true,
        });
    }

    fn add(self: &Arc<Self>, ring: Ring) {
        {
            let mut rings = self.lock();
            // Новое срабатывание той же задачи заменяет прежнюю карточку.
            rings.retain(|r| r.item_id != ring.item_id);
            rings.insert(0, ring.clone());
        }
        self.update();
        if ring.sounding {
            let seconds = self.core.settings.get().ring_seconds_for(ring.kind != FireKind::Reminder);
            let me = self.clone();
            let id = ring.id.clone();
            tauri::async_runtime::spawn(async move {
                tokio::time::sleep(Duration::from_secs(u64::from(seconds))).await;
                me.quiet(&id);
            });
        }
        if !ring.test {
            self.spawn_echo(&ring);
        }
    }

    /// Звук отзвенел — карточка остаётся тихой.
    fn quiet(&self, ring_id: &str) {
        let changed = {
            let mut rings = self.lock();
            let mut changed = false;
            for r in rings.iter_mut().filter(|r| r.id == ring_id && r.sounding) {
                r.sounding = false;
                changed = true;
            }
            changed
        };
        if changed {
            self.update();
        }
    }

    fn take(&self, ring_id: &str) -> Option<Ring> {
        let mut rings = self.lock();
        let index = rings.iter().position(|r| r.id == ring_id)?;
        Some(rings.remove(index))
    }

    pub fn done(self: &Arc<Self>, ring_id: &str) {
        let Some(ring) = self.take(ring_id) else { return };
        self.update();
        if ring.test {
            return;
        }
        let _ = self.core.repo.mark_done(&ring.item_id, now_ms());
        self.core.sync.record_ack(&ring.item_id, ring.fired_at, ring.offset_min, "done", None);
    }

    pub fn snooze(self: &Arc<Self>, ring_id: &str, minutes: i32) {
        let Some(ring) = self.take(ring_id) else { return };
        self.update();
        if ring.test {
            return;
        }
        let until = reminders::snooze_until(now_ms(), minutes);
        let _ = self.core.repo.snooze(&ring.item_id, until);
        self.core.sync.record_ack(&ring.item_id, ring.fired_at, ring.offset_min, "snooze", Some(until));
    }

    pub fn open(self: &Arc<Self>, ring_id: &str) {
        let Some(ring) = self.take(ring_id) else { return };
        self.update();
        if ring.test {
            return;
        }
        self.core.sync.record_ack(&ring.item_id, ring.fired_at, ring.offset_min, "open", None);
        let app = self.app.clone();
        let id = ring.item_id.clone();
        let _ = self.app.run_on_main_thread(move || panel::show(&app, panel::Intent::Item { id }, false));
    }

    pub fn dismiss(self: &Arc<Self>, ring_id: &str) {
        let Some(ring) = self.take(ring_id) else { return };
        self.update();
        if !ring.test {
            self.core.sync.record_ack(&ring.item_id, ring.fired_at, ring.offset_min, "dismiss", None);
        }
    }

    /// Задачу закрыли, удалили или поменяли здесь — её звонок больше не нужен.
    pub fn on_items_changed(&self, ids: &[String], local: bool) {
        let changed = {
            let mut rings = self.lock();
            let before = rings.len();
            rings.retain(|r| {
                if !ids.contains(&r.item_id) || r.test {
                    return true;
                }
                let open = self.core.repo.get(&r.item_id).ok().flatten().is_some_and(|i| i.is_open());
                open && !local
            });
            rings.len() != before
        };
        if changed {
            self.update();
        }
    }

    /// Звук и окно — по тому, какие карточки сейчас есть.
    fn update(&self) {
        let view = self.view();
        let sounding = view.rings.iter().any(|r| r.sounding);
        if sounding && !self.playing.load(Ordering::SeqCst) {
            let s = self.core.settings.get();
            if let Some(sound) = sound::resolve(s.sound_mode, s.sound_path.as_deref()) {
                self.audio.play(sound);
            }
            self.playing.store(true, Ordering::SeqCst);
        } else if !sounding && self.playing.load(Ordering::SeqCst) {
            self.audio.stop();
            self.playing.store(false, Ordering::SeqCst);
        }

        let app = self.app.clone();
        let height = *self.height.lock().unwrap_or_else(|p| p.into_inner());
        let _ = self.app.run_on_main_thread(move || {
            let existing = app.get_webview_window(LABEL);
            match existing {
                Some(w) if view.rings.is_empty() => {
                    let _ = w.destroy();
                }
                Some(w) => {
                    let _ = w.emit("rings", &view);
                }
                None if !view.rings.is_empty() => open_window(&app, height),
                None => {}
            }
        });
    }

    /// Окно просит размер под свои карточки — в точках страницы, до масштаба программы.
    pub fn fit(&self, height: f64) {
        let height = height.clamp(120.0, 640.0);
        *self.height.lock().unwrap_or_else(|p| p.into_inner()) = height;
        self.refit();
    }

    /// Размер окна под карточки с нынешним масштабом программы.
    pub fn refit(&self) {
        let height = *self.height.lock().unwrap_or_else(|p| p.into_inner());
        let app = self.app.clone();
        let _ = self.app.run_on_main_thread(move || {
            if let Some(w) = app.get_webview_window(LABEL) {
                let zoom = crate::zoom::factor(&app);
                let _ = w.set_zoom(zoom);
                let _ = w.set_size(LogicalSize::new(WIDTH * zoom, height * zoom));
                position(&app, &w, height * zoom, zoom);
            }
        });
    }

    fn spawn_echo(self: &Arc<Self>, ring: &Ring) {
        let me = self.clone();
        let ring_id = ring.id.clone();
        let item_id = ring.item_id.clone();
        let fire_at = ring.fired_at;
        tauri::async_runtime::spawn(async move {
            tokio::time::sleep(ECHO_FIRST).await;
            let known = me.core.sync.known_to_server(&item_id);
            loop {
                if !me.has(&ring_id) {
                    return;
                }
                let Some(session) = me.core.account.current() else { return };
                if me.core.account.needs_login() {
                    return;
                }
                if let Ok(state) = me.core.sync.api().ack_state(&session, &item_id, fire_at).await {
                    if state.answered_elsewhere(known) {
                        // Сначала забрать сам ответ (закрытую задачу, перенос), потом замолчать.
                        me.core.sync.request_sync(Some(0));
                        if me.take(&ring_id).is_some() {
                            me.update();
                        }
                        return;
                    }
                }
                let wait = if me.sounding(&ring_id) { ECHO_WHILE_SOUNDING } else { ECHO_AFTER };
                tokio::time::sleep(wait).await;
            }
        });
    }
}

fn open_window(app: &AppHandle, height: f64) {
    // Новое окно — на экране, где сейчас мышь: там человек и смотрит.
    let Some(monitor) = panel::cursor_monitor(app) else { return };
    let zoom = crate::zoom::factor(app);
    let height = height * zoom;
    let (x, y) = corner_position(app, &monitor, height, zoom);
    let scale = monitor.scale_factor();
    // Видимым окно создаётся сразу и без фокуса: так Windows показывает его, не
    // забирая фокус у того, кто сейчас печатает. Показ уже созданного окна его бы забрал.
    let built = WebviewWindowBuilder::new(app, LABEL, WebviewUrl::App("reminder.html".into()))
        .title("forgetmenot")
        .inner_size(WIDTH * zoom, height)
        .position(f64::from(x) / scale, f64::from(y) / scale)
        .decorations(false)
        .resizable(false)
        .always_on_top(true)
        .skip_taskbar(true)
        .shadow(true)
        .focused(false)
        .visible(true)
        // Окно напоминания всегда тёмное — и до отрисовки страницы тоже.
        .background_color(Color(0x13, 0x1B, 0x26, 0xFF))
        .build();
    match built {
        Ok(w) => {
            let _ = w.set_zoom(zoom);
            position(app, &w, height, zoom);
        }
        Err(e) => log::error!("окно напоминания не открылось: {e}"),
    }
}

/// Угол рабочей области экрана, в физических пикселях. `height` — уже с масштабом программы.
fn corner_position(app: &AppHandle, monitor: &Monitor, height: f64, zoom: f64) -> (i32, i32) {
    let area = monitor.work_area();
    let scale = monitor.scale_factor();
    let (w_px, h_px, m) = ((WIDTH * zoom * scale) as i32, (height * scale) as i32, (MARGIN * scale) as i32);
    let (left, top) = (area.position.x, area.position.y);
    let (right, bottom) = (left + area.size.width as i32, top + area.size.height as i32);
    let corner = app.state::<crate::state::AppState>().core.settings.get().reminder_corner;
    match corner {
        Corner::BottomRight => (right - w_px - m, bottom - h_px - m),
        Corner::TopRight => (right - w_px - m, top + m),
        Corner::BottomLeft => (left + m, bottom - h_px - m),
        Corner::TopLeft => (left + m, top + m),
    }
}

/// Окно остаётся на своём экране, даже если мышь ушла на другой.
fn position(app: &AppHandle, w: &tauri::WebviewWindow, height: f64, zoom: f64) {
    let monitor = w.current_monitor().ok().flatten().or_else(|| panel::cursor_monitor(app));
    if let Some(monitor) = monitor {
        let (x, y) = corner_position(app, &monitor, height, zoom);
        let _ = w.set_position(PhysicalPosition::new(x, y));
    }
}
