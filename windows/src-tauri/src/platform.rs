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

/// Открыть файл или адрес программой по умолчанию.
///
/// ShellExecute передаёт открытие расширениям оболочки через COM — так
/// открываются, например, «Фотографии» и Edge, — и Microsoft требует, чтобы
/// поток был заранее подготовлен к COM в однопоточном режиме. Фоновые потоки
/// программы к нему не готовы, поэтому открываем из своего короткого потока.
/// Ждать его можно только не из главного потока: вызывайте из `async`-команд.
#[cfg(windows)]
pub fn open(target: &std::ffi::OsStr) -> Result<(), String> {
    use std::os::windows::ffi::OsStrExt;
    let file: Vec<u16> = target.encode_wide().chain(std::iter::once(0)).collect();
    let code = std::thread::Builder::new()
        .name("forgetmenot-open".into())
        .spawn(move || {
            use windows_sys::Win32::System::Com::{
                CoInitializeEx, CoUninitialize, COINIT_APARTMENTTHREADED, COINIT_DISABLE_OLE1DDE,
            };
            use windows_sys::Win32::UI::Shell::ShellExecuteW;
            use windows_sys::Win32::UI::WindowsAndMessaging::SW_SHOWNORMAL;
            let verb: Vec<u16> = "open\0".encode_utf16().collect();
            unsafe {
                let com = CoInitializeEx(std::ptr::null(), (COINIT_APARTMENTTHREADED | COINIT_DISABLE_OLE1DDE) as u32);
                let result = ShellExecuteW(
                    std::ptr::null_mut(),
                    verb.as_ptr(),
                    file.as_ptr(),
                    std::ptr::null(),
                    std::ptr::null(),
                    SW_SHOWNORMAL,
                );
                if com >= 0 {
                    CoUninitialize();
                }
                result as isize
            }
        })
        .map_err(|e| e.to_string())?
        .join()
        .map_err(|_| "ShellExecute: поток открытия упал".to_string())?;
    // По документации успех — любое значение больше 32.
    if code > 32 {
        Ok(())
    } else {
        Err(format!("ShellExecute: {code}"))
    }
}

#[cfg(not(windows))]
pub fn open(target: &std::ffi::OsStr) -> Result<(), String> {
    std::process::Command::new("xdg-open").arg(target).spawn().map(|_| ()).map_err(|e| e.to_string())
}

/// Показать файл в Проводнике, выделенным.
#[cfg(windows)]
pub fn reveal(path: &std::path::Path) -> Result<(), String> {
    let mut arg = std::ffi::OsString::from("/select,");
    arg.push(path.as_os_str());
    std::process::Command::new("explorer.exe").arg(arg).spawn().map(|_| ()).map_err(|e| e.to_string())
}

#[cfg(not(windows))]
pub fn reveal(path: &std::path::Path) -> Result<(), String> {
    open(path.parent().unwrap_or(path).as_os_str())
}
