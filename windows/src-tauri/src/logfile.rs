//! Журнал в файл: предупреждения, ошибки и сбои — чтобы было что посмотреть,
//! если на компьютере что-то пошло не так. Пароли, ключи и тексты задач сюда
//! не пишутся. Файл не растёт бесконечно: после мегабайта начинается новый,
//! прежний остаётся рядом как forgetmenot.old.log. Одинаковые строки подряд
//! (сервер недоступен полчаса) пишутся один раз со счётчиком.

use std::fs::{self, File, OpenOptions};
use std::io::Write;
use std::path::{Path, PathBuf};
use std::sync::Mutex;

use fmn_core::time::{local, now_ms};
use log::{LevelFilter, Log, Metadata, Record};

const MAX_SIZE: u64 = 1024 * 1024;

struct Inner {
    file: File,
    size: u64,
    last: String,
    repeats: u32,
}

struct FileLog {
    path: PathBuf,
    old: PathBuf,
    inner: Mutex<Inner>,
}

impl FileLog {
    fn write(&self, inner: &mut Inner, line: &str) {
        if inner.size + line.len() as u64 > MAX_SIZE {
            let _ = fs::rename(&self.path, &self.old);
            if let Ok(file) = OpenOptions::new().create(true).append(true).open(&self.path) {
                inner.file = file;
                inner.size = 0;
            }
        }
        if inner.file.write_all(line.as_bytes()).is_ok() {
            inner.size += line.len() as u64;
        }
    }
}

impl Log for FileLog {
    fn enabled(&self, metadata: &Metadata) -> bool {
        metadata.level() <= log::Level::Warn
    }

    fn log(&self, record: &Record) {
        if !self.enabled(record.metadata()) {
            return;
        }
        let message = format!("{} {}: {}", record.level(), record.target(), record.args());
        let Ok(mut inner) = self.inner.lock() else { return };
        if message == inner.last {
            inner.repeats += 1;
            return;
        }
        let stamp = local(now_ms()).format("%Y-%m-%d %H:%M:%S");
        if inner.repeats > 0 {
            let line = format!("{stamp} (предыдущая строка повторилась ещё {} раз)\n", inner.repeats);
            self.write(&mut inner, &line);
        }
        let line = format!("{stamp} {message}\n");
        self.write(&mut inner, &line);
        inner.last = message;
        inner.repeats = 0;
    }

    fn flush(&self) {
        if let Ok(mut inner) = self.inner.lock() {
            let _ = inner.file.flush();
        }
    }
}

/// Включить журнал в папке `dir`. Не получилось — приложение работает без журнала.
pub fn init(dir: &Path) {
    if fs::create_dir_all(dir).is_err() {
        return;
    }
    let path = dir.join("forgetmenot.log");
    let old = dir.join("forgetmenot.old.log");
    if fs::metadata(&path).is_ok_and(|m| m.len() > MAX_SIZE) {
        let _ = fs::rename(&path, &old);
    }
    let Ok(file) = OpenOptions::new().create(true).append(true).open(&path) else { return };
    let size = file.metadata().map(|m| m.len()).unwrap_or(0);
    let logger = FileLog { path, old, inner: Mutex::new(Inner { file, size, last: String::new(), repeats: 0 }) };
    // Журнал живёт до конца работы программы.
    if log::set_logger(Box::leak(Box::new(logger))).is_err() {
        return;
    }
    log::set_max_level(LevelFilter::Warn);
    // Окна консоли у приложения нет — сбой иначе пропал бы бесследно.
    let default_hook = std::panic::take_hook();
    std::panic::set_hook(Box::new(move |info| {
        log::error!("сбой: {info}");
        log::logger().flush();
        default_hook(info);
    }));
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn repeats_are_folded_and_file_rotates() {
        let dir = std::env::temp_dir().join(format!("fmn-log-{}", std::process::id()));
        let _ = fs::remove_dir_all(&dir);
        fs::create_dir_all(&dir).unwrap();
        let path = dir.join("forgetmenot.log");
        let file = OpenOptions::new().create(true).append(true).open(&path).unwrap();
        let logger = FileLog {
            path: path.clone(),
            old: dir.join("forgetmenot.old.log"),
            inner: Mutex::new(Inner { file, size: 0, last: String::new(), repeats: 0 }),
        };
        let record = |text: &str| {
            logger.log(&Record::builder().level(log::Level::Warn).target("t").args(format_args!("{text}")).build());
        };
        record("нет связи");
        record("нет связи");
        record("нет связи");
        record("связь есть");
        let text = fs::read_to_string(&path).unwrap();
        assert_eq!(text.matches("нет связи").count(), 1);
        assert!(text.contains("повторилась ещё 2 раз"));
        assert!(text.contains("связь есть"));

        let big = "x".repeat(200_000);
        for i in 0..6 {
            record(&format!("{i}{big}"));
        }
        assert!(dir.join("forgetmenot.old.log").exists());
        assert!(fs::metadata(&path).unwrap().len() <= MAX_SIZE);
        let _ = fs::remove_dir_all(&dir);
    }
}
