//! Значок в трее: щелчок — открыть или спрятать панель, меню — остальное.

use tauri::menu::{Menu, MenuItem, PredefinedMenuItem};
use tauri::tray::{MouseButton, MouseButtonState, TrayIconBuilder, TrayIconEvent};
use tauri::{AppHandle, Wry};

use crate::panel::{self, Intent};

pub const ID: &str = "main";

fn labels(lang: &str) -> [&'static str; 5] {
    if lang == "en" {
        ["Open panel", "Main window", "New entry", "Settings", "Quit"]
    } else {
        ["Открыть панель", "Главное окно", "Новая запись", "Настройки", "Выход"]
    }
}

fn menu(app: &AppHandle, lang: &str) -> tauri::Result<Menu<Wry>> {
    let [open, main, new, settings, quit] = labels(lang);
    Menu::with_items(
        app,
        &[
            &MenuItem::with_id(app, "open", open, true, None::<&str>)?,
            &MenuItem::with_id(app, "main", main, true, None::<&str>)?,
            &MenuItem::with_id(app, "new", new, true, None::<&str>)?,
            &MenuItem::with_id(app, "settings", settings, true, None::<&str>)?,
            &PredefinedMenuItem::separator(app)?,
            &MenuItem::with_id(app, "quit", quit, true, None::<&str>)?,
        ],
    )
}

pub fn create(app: &AppHandle, lang: &str) -> tauri::Result<()> {
    let icon = app.default_window_icon().cloned().ok_or_else(|| tauri::Error::AssetNotFound("icon".into()))?;
    TrayIconBuilder::with_id(ID)
        .icon(icon)
        .tooltip("forgetmenot")
        .menu(&menu(app, lang)?)
        .show_menu_on_left_click(false)
        .on_menu_event(|app, event| match event.id().as_ref() {
            "open" => panel::show(app, Intent::None, false),
            "main" => {
                // Окно — из отдельного потока, как и из меню панели (см. commands::main_open).
                let app = app.clone();
                tauri::async_runtime::spawn_blocking(move || crate::main_window::open(&app, None));
            }
            "new" => panel::show(app, Intent::QuickAdd, false),
            "settings" => panel::show(app, Intent::Settings, false),
            "quit" => app.exit(0),
            _ => {}
        })
        .on_tray_icon_event(|tray, event| {
            if let TrayIconEvent::Click { button: MouseButton::Left, button_state: MouseButtonState::Up, .. } = event {
                panel::toggle(tray.app_handle(), Intent::None);
            }
        })
        .build(app)?;
    Ok(())
}

/// Язык экрана поменялся — меню в трее говорит на нём же.
pub fn relabel(app: &AppHandle, lang: &str) {
    if let (Some(tray), Ok(menu)) = (app.tray_by_id(ID), menu(app, lang)) {
        let _ = tray.set_menu(Some(menu));
    }
}
