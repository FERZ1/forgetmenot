//! Масштаб окон программы (0.5.1). На 4K-мониторе без масштабирования Windows
//! всё мелкое: масштаб умножается на системный и задаётся в настройках или
//! Ctrl+колесом. Хранится на этом компьютере. Вместе с содержимым растут и окна:
//! панель шире, окно звонка больше, у главного окна больше наименьший размер.

use tauri::{AppHandle, Manager};

use crate::state::AppState;
use crate::{main_window, panel, ring};

/// Масштаб как множитель: 125 % — 1.25.
pub fn factor(app: &AppHandle) -> f64 {
    app.state::<AppState>().core.settings.get().zoom_factor()
}

/// Применить масштаб ко всем окнам. Зовётся не из обработчика WebView2 (см. main_open):
/// окна меняются через цикл событий.
pub fn apply(app: &AppHandle) {
    let f = factor(app);
    for label in [panel::LABEL, main_window::LABEL, ring::LABEL] {
        if let Some(w) = app.get_webview_window(label) {
            let _ = w.set_zoom(f);
        }
    }
    panel::refit(app);
    main_window::refit(app);
    app.state::<AppState>().ringer.refit();
}
