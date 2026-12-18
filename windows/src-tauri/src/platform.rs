//! Немного прямых вызовов Windows — то, чего нет в Tauri. На других
//! системах (сборка для проверок) — безопасные заглушки.

/// Где мышь, в физических пикселях. Прямой вызов дешевле, чем через окно
/// приложения, — а спрашивать приходится 16 раз в секунду.
#[cfg(windows)]
pub fn cursor_position() -> Option<(f64, f64)> {
    use windows_sys::Win32::Foundation::POINT;
    use windows_sys::Win32::UI::WindowsAndMessaging::GetCursorPos;
    let mut point = POINT { x: 0, y: 0 };
    let ok = unsafe { GetCursorPos(&mut point) };
    (ok != 0).then(|| (f64::from(point.x), f64::from(point.y)))
}

#[cfg(not(windows))]
pub fn cursor_position() -> Option<(f64, f64)> {
    None
}

/// Нажата ли кнопка мыши: тянут полосу прокрутки у края экрана — панель не выезжает.
#[cfg(windows)]
pub fn mouse_button_down() -> bool {
    use windows_sys::Win32::UI::Input::KeyboardAndMouse::{GetAsyncKeyState, VK_LBUTTON, VK_RBUTTON};
    // Старший бит — клавиша нажата прямо сейчас.
    let down = |key: u16| unsafe { (GetAsyncKeyState(i32::from(key)) as u16 & 0x8000) != 0 };
    down(VK_LBUTTON) || down(VK_RBUTTON)
}

#[cfg(not(windows))]
pub fn mouse_button_down() -> bool {
    false
}

/// Идёт полноэкранная игра, видео или презентация — панель у края не выезжает.
#[cfg(windows)]
pub fn fullscreen_app() -> bool {
    use windows_sys::Win32::UI::Shell::{
        SHQueryUserNotificationState, QUNS_BUSY, QUNS_PRESENTATION_MODE, QUNS_RUNNING_D3D_FULL_SCREEN,
    };
    let mut state = 0;
    let result = unsafe { SHQueryUserNotificationState(&mut state) };
    result == 0 && matches!(state, QUNS_BUSY | QUNS_RUNNING_D3D_FULL_SCREEN | QUNS_PRESENTATION_MODE)
}

#[cfg(not(windows))]
pub fn fullscreen_app() -> bool {
    false
}
