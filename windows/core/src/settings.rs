//! Настройки компьютера. Тихие часы общие для всех устройств и ездят через
//! сервер; остальное — своё у каждого компьютера.

use std::sync::{Arc, RwLock};

use serde::{Deserialize, Serialize};

use crate::reminders::{QuietHours, QuietHoursDto};
use crate::store::Store;

#[derive(Clone, Copy, Debug, Default, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "lowercase")]
pub enum Theme {
    #[default]
    System,
    Light,
    Dark,
}

/// Тёмная тема на выбор (0.10.0); ключи — как в tools/themes/themes.json.
#[derive(Clone, Copy, Debug, Default, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "lowercase")]
pub enum DarkTheme {
    /// Original Blue — нынешняя тёмная.
    #[default]
    Blue,
    Mint,
    Lavender,
    Oled,
    Coffee,
}

/// Светлая тема на выбор (0.10.0): нынешняя «Классическая» или Ivory.
#[derive(Clone, Copy, Debug, Default, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "lowercase")]
pub enum LightTheme {
    #[default]
    Classic,
    Ivory,
}

impl DarkTheme {
    pub const ALL: [DarkTheme; 5] = [DarkTheme::Blue, DarkTheme::Mint, DarkTheme::Lavender, DarkTheme::Oled, DarkTheme::Coffee];

    /// Фон темы (paper) — окно до загрузки страницы не мелькает другим цветом.
    pub fn paper(self) -> (u8, u8, u8) {
        match self {
            DarkTheme::Blue => (0x0B, 0x10, 0x18),
            DarkTheme::Mint => (0x16, 0x18, 0x1B),
            DarkTheme::Lavender => (0x1B, 0x17, 0x22),
            DarkTheme::Oled => (0x00, 0x00, 0x00),
            DarkTheme::Coffee => (0x1C, 0x19, 0x17),
        }
    }
}

impl LightTheme {
    pub const ALL: [LightTheme; 2] = [LightTheme::Classic, LightTheme::Ivory];

    pub fn paper(self) -> (u8, u8, u8) {
        match self {
            LightTheme::Classic => (0xF2, 0xF5, 0xFA),
            LightTheme::Ivory => (0xF8, 0xF6, 0xF0),
        }
    }
}

/// «#17654f», « 17654F » → «#17654F»; не цвет — None.
pub fn clean_accent(value: &str) -> Option<String> {
    let v = value.trim().trim_start_matches('#').to_ascii_uppercase();
    (v.len() == 6 && v.chars().all(|c| c.is_ascii_hexdigit())).then(|| format!("#{v}"))
}

#[derive(Clone, Copy, Debug, Default, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "lowercase")]
pub enum Language {
    #[default]
    System,
    Ru,
    En,
}

#[derive(Clone, Copy, Debug, Default, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "lowercase")]
pub enum SoundMode {
    /// Будильник Windows (C:\Windows\Media\Alarm01.wav), а если его нет — свой сигнал.
    #[default]
    Default,
    /// Файл, выбранный человеком.
    Custom,
    /// Только окно, без звука.
    Silent,
}

/// Угол экрана, в котором появляется окно напоминания.
#[derive(Clone, Copy, Debug, Default, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "kebab-case")]
pub enum Corner {
    #[default]
    BottomRight,
    TopRight,
    BottomLeft,
    TopLeft,
}

/// Что открывает главное окно при запуске программы (0.10.2). Своё у каждого
/// компьютера. Незнакомое значение (из версии новее) — «Сегодня», а не сброс
/// всех настроек; поэтому «Сегодня» — последним (так требует serde(other)).
#[derive(Clone, Copy, Debug, Default, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "lowercase")]
pub enum StartScreen {
    Calendar,
    Notes,
    Payments,
    Servers,
    #[default]
    #[serde(other)]
    Today,
}

pub const RING_CHOICES: [u32; 4] = [30, 60, 120, 300];
/// Масштаб окон программы, проценты: шаги для Ctrl+колеса и Ctrl+плюс/минус.
pub const ZOOM_STEPS: [u32; 9] = [80, 90, 100, 110, 125, 150, 175, 200, 250];
pub const ZOOM_MIN: u32 = 80;
pub const ZOOM_MAX: u32 = 250;
pub const PRE_REMINDER_SECONDS: u32 = 20;
pub const DEFAULT_HOTKEY: &str = "Ctrl+Alt+N";

#[derive(Clone, Debug, PartialEq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase", default)]
pub struct Settings {
    pub theme: Theme,
    /// Темы для тёмного и светлого режима и свой акцентный цвет (0.10.0) — свои у
    /// каждого компьютера. Цвет — «#RRGGBB», нет — цвет темы.
    pub dark_theme: DarkTheme,
    pub light_theme: LightTheme,
    pub accent: Option<String>,
    pub language: Language,
    pub sound_mode: SoundMode,
    pub sound_path: Option<String>,
    pub sound_title: Option<String>,
    /// Сколько звонит срок и повтор; предупреждения заранее звонят короче.
    pub ring_seconds: u32,
    pub quiet: QuietHoursDto,
    /// Горячая клавиша панели; пусто — без неё.
    pub hotkey: String,
    /// Панель выезжает, если подвести мышь к правому краю экрана.
    pub hot_edge: bool,
    pub reminder_corner: Corner,
    pub autostart: bool,
    /// Масштаб всех окон программы, проценты (0.5.1): поверх масштаба Windows —
    /// на 4K-мониторе без него всё мелкое. Свой у каждого компьютера.
    pub zoom: u32,
    /// Раздел «Серверы» (этап 8). Выключен — раздел виден, только если серверы уже
    /// заведены (на другом устройстве): друзьям, которым он не нужен, он не мешает.
    pub servers: bool,
    /// Экран главного окна при запуске (0.10.2).
    pub start_screen: StartScreen,
}

impl Default for Settings {
    fn default() -> Self {
        Settings {
            theme: Theme::System,
            dark_theme: DarkTheme::Blue,
            light_theme: LightTheme::Classic,
            accent: None,
            language: Language::System,
            sound_mode: SoundMode::Default,
            sound_path: None,
            sound_title: None,
            ring_seconds: 60,
            quiet: QuietHours::default().into(),
            hotkey: DEFAULT_HOTKEY.to_string(),
            hot_edge: true,
            reminder_corner: Corner::BottomRight,
            autostart: true,
            zoom: 100,
            servers: false,
            start_screen: StartScreen::Today,
        }
    }
}

impl Settings {
    pub fn quiet_hours(&self) -> QuietHours {
        self.quiet.parse().unwrap_or_default()
    }

    /// Предупреждение заранее — короткий сигнал, срок и повтор — полный звонок.
    pub fn ring_seconds_for(&self, deadline_or_snooze: bool) -> u32 {
        if deadline_or_snooze {
            self.ring_seconds
        } else {
            self.ring_seconds.min(PRE_REMINDER_SECONDS)
        }
    }

    /// Приводит присланное с экрана к допустимым значениям.
    pub fn sanitized(mut self) -> Settings {
        if !RING_CHOICES.contains(&self.ring_seconds) {
            self.ring_seconds = 60;
        }
        if self.quiet.parse().is_none() {
            self.quiet = QuietHours::default().into();
        } else if let Some(q) = self.quiet.parse() {
            self.quiet = q.into();
        }
        if self.sound_mode == SoundMode::Custom && self.sound_path.as_deref().is_none_or(str::is_empty) {
            self.sound_mode = SoundMode::Default;
        }
        self.hotkey = self.hotkey.trim().to_string();
        self.accent = self.accent.as_deref().and_then(clean_accent);
        self.zoom = self.zoom.clamp(ZOOM_MIN, ZOOM_MAX);
        self
    }

    /// Масштаб как множитель: 125 % — 1.25.
    pub fn zoom_factor(&self) -> f64 {
        f64::from(self.zoom.clamp(ZOOM_MIN, ZOOM_MAX)) / 100.0
    }
}

const KEY: &str = "settings";

/// Настройки в памяти с записью в базу при каждом изменении.
pub struct SettingsStore {
    store: Arc<Store>,
    current: RwLock<Settings>,
}

impl SettingsStore {
    pub fn new(store: Arc<Store>) -> SettingsStore {
        let current = store
            .kv_get(KEY)
            .ok()
            .flatten()
            .and_then(|json| serde_json::from_str::<Settings>(&json).ok())
            .unwrap_or_default()
            .sanitized();
        SettingsStore { store, current: RwLock::new(current) }
    }

    pub fn get(&self) -> Settings {
        self.current.read().unwrap_or_else(|p| p.into_inner()).clone()
    }

    /// Записать новые настройки. Возвращает (было, стало).
    pub fn update(&self, f: impl FnOnce(&mut Settings)) -> (Settings, Settings) {
        let mut guard = self.current.write().unwrap_or_else(|p| p.into_inner());
        let before = guard.clone();
        let mut next = before.clone();
        f(&mut next);
        let next = next.sanitized();
        if let Ok(json) = serde_json::to_string(&next) {
            if let Err(e) = self.store.kv_set(KEY, &json) {
                log::warn!("настройки не записались: {e}");
            }
        }
        *guard = next.clone();
        (before, next)
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn theme_choice_and_accent_are_kept_and_cleaned() {
        let old: Settings = serde_json::from_str(r#"{"theme":"dark"}"#).unwrap();
        assert_eq!((old.dark_theme, old.light_theme, old.accent.clone()), (DarkTheme::Blue, LightTheme::Classic, None));
        let s: Settings =
            serde_json::from_str(r#"{"darkTheme":"coffee","lightTheme":"ivory","accent":" 17654f "}"#).unwrap();
        let s = s.sanitized();
        assert_eq!((s.dark_theme, s.light_theme), (DarkTheme::Coffee, LightTheme::Ivory));
        assert_eq!(s.accent.as_deref(), Some("#17654F"));
        assert_eq!(Settings { accent: Some("синий".into()), ..Settings::default() }.sanitized().accent, None);
        assert_eq!(Settings { accent: Some("#12345".into()), ..Settings::default() }.sanitized().accent, None);
        let json = serde_json::to_value(&s).unwrap();
        assert_eq!((json["darkTheme"].as_str(), json["lightTheme"].as_str()), (Some("coffee"), Some("ivory")));
    }

    #[test]
    fn window_background_matches_the_shared_palettes() {
        let path = std::path::Path::new(env!("CARGO_MANIFEST_DIR")).join("../../tools/themes/themes.json");
        let themes: serde_json::Value = serde_json::from_str(&std::fs::read_to_string(path).unwrap()).unwrap();
        let hex = |(r, g, b): (u8, u8, u8)| format!("#{r:02X}{g:02X}{b:02X}");
        for t in DarkTheme::ALL {
            let key = serde_json::to_value(t).unwrap();
            assert_eq!(themes["dark"][key.as_str().unwrap()]["paper"], hex(t.paper()), "{key}");
        }
        for t in LightTheme::ALL {
            let key = serde_json::to_value(t).unwrap();
            assert_eq!(themes["light"][key.as_str().unwrap()]["paper"], hex(t.paper()), "{key}");
        }
        // И наоборот: в источнике нет тем, которых не знает программа.
        assert_eq!(themes["dark"].as_object().unwrap().len(), DarkTheme::ALL.len());
        assert_eq!(themes["light"].as_object().unwrap().len(), LightTheme::ALL.len());
    }

    #[test]
    fn defaults_and_persistence() {
        let store = Arc::new(Store::in_memory().unwrap());
        let s = SettingsStore::new(store.clone());
        assert_eq!(s.get().hotkey, "Ctrl+Alt+N");
        assert!(s.get().hot_edge && s.get().autostart);
        assert_eq!(s.get().quiet.from, "23:00");
        s.update(|x| {
            x.ring_seconds = 120;
            x.quiet.from = "22:30".into();
        });
        let again = SettingsStore::new(store);
        assert_eq!(again.get().ring_seconds, 120);
        assert_eq!(again.get().quiet_hours().from, chrono::NaiveTime::from_hms_opt(22, 30, 0).unwrap());
    }

    #[test]
    fn bad_values_are_fixed() {
        let mut x = Settings { ring_seconds: 7, ..Settings::default() };
        x.quiet.to = "26:00".into();
        x.sound_mode = SoundMode::Custom;
        let x = x.sanitized();
        assert_eq!(x.ring_seconds, 60);
        assert_eq!(x.quiet.to, "08:00");
        assert_eq!(x.sound_mode, SoundMode::Default);
        assert_eq!(x.ring_seconds_for(false), PRE_REMINDER_SECONDS);
    }

    #[test]
    fn start_screen_is_kept_and_unknown_means_today() {
        let old: Settings = serde_json::from_str(r#"{"theme":"dark"}"#).unwrap();
        assert_eq!(old.start_screen, StartScreen::Today);
        let s: Settings = serde_json::from_str(r#"{"startScreen":"payments","zoom":125}"#).unwrap();
        assert_eq!(s.start_screen, StartScreen::Payments);
        assert_eq!(serde_json::to_value(&s).unwrap()["startScreen"], "payments");
        for (text, screen) in [("calendar", StartScreen::Calendar), ("notes", StartScreen::Notes), ("servers", StartScreen::Servers)] {
            let s: Settings = serde_json::from_str(&format!(r#"{{"startScreen":"{text}"}}"#)).unwrap();
            assert_eq!(s.start_screen, screen, "{text}");
        }
        // Значение из версии новее не сбрасывает остальные настройки.
        let newer: Settings = serde_json::from_str(r#"{"startScreen":"week","zoom":150}"#).unwrap();
        assert_eq!((newer.start_screen, newer.zoom), (StartScreen::Today, 150));
    }

    #[test]
    fn zoom_is_kept_in_range_and_old_settings_get_100() {
        let old: Settings = serde_json::from_str(r#"{"theme":"dark","ringSeconds":60}"#).unwrap();
        assert_eq!(old.zoom, 100);
        assert!((old.zoom_factor() - 1.0).abs() < f64::EPSILON);
        assert_eq!(Settings { zoom: 500, ..Settings::default() }.sanitized().zoom, ZOOM_MAX);
        assert_eq!(Settings { zoom: 10, ..Settings::default() }.sanitized().zoom, ZOOM_MIN);
        assert!((Settings { zoom: 125, ..Settings::default() }.zoom_factor() - 1.25).abs() < 1e-9);
    }
}
