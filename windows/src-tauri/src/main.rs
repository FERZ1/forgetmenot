// В выпускной сборке у приложения нет консольного окна.
#![cfg_attr(not(debug_assertions), windows_subsystem = "windows")]

fn main() {
    forgetmenot_lib::run();
}
