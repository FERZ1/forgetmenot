//! Файлы вложений на этом компьютере: папка, в которой каждый файл назван по
//! id вложения. Имя для человека живёт в описании вложения (в записи), а на
//! диске его нет — так файл с любым именем не станет путём куда-то ещё.

use std::fs::{self, File};
use std::io::{self, Read, Write};
use std::path::{Path, PathBuf};

use sha2::{Digest, Sha256};

use crate::model::MAX_ATTACHMENT_BYTES;

#[derive(Debug, thiserror::Error)]
pub enum FileError {
    #[error("файл больше 25 МБ")]
    TooLarge,
    #[error("пустой файл")]
    Empty,
    #[error("{0}")]
    Io(#[from] io::Error),
}

/// Что получилось при добавлении файла.
#[derive(Clone, Debug, PartialEq, Eq)]
pub struct Imported {
    pub size: i64,
    pub sha256: String,
}

pub struct Files {
    dir: PathBuf,
}

fn hex(bytes: &[u8]) -> String {
    bytes.iter().map(|b| format!("{b:02x}")).collect()
}

pub fn sha256_hex(content: &[u8]) -> String {
    hex(&Sha256::digest(content))
}

impl Files {
    pub fn new(dir: PathBuf) -> Files {
        Files { dir }
    }

    pub fn dir(&self) -> &Path {
        &self.dir
    }

    /// Путь файла вложения. id приходит и с сервера, поэтому в нём допустимы
    /// только буквы, цифры и дефис — никаких «..» и разделителей.
    pub fn path(&self, id: &str) -> Option<PathBuf> {
        let safe = !id.is_empty() && id.len() <= 64 && id.chars().all(|c| c.is_ascii_alphanumeric() || c == '-');
        safe.then(|| self.dir.join(id))
    }

    pub fn exists(&self, id: &str) -> bool {
        self.path(id).is_some_and(|p| p.is_file())
    }

    /// Скопировать выбранный человеком файл к себе, посчитав размер и отпечаток.
    pub fn import(&self, id: &str, source: &Path) -> Result<Imported, FileError> {
        let target = self.path(id).ok_or_else(|| io::Error::other("неверный id вложения"))?;
        fs::create_dir_all(&self.dir)?;
        let mut input = File::open(source)?;
        if input.metadata()?.len() > MAX_ATTACHMENT_BYTES {
            return Err(FileError::TooLarge);
        }
        let part = target.with_extension("part");
        let result = (|| {
            let mut output = File::create(&part)?;
            let mut hasher = Sha256::new();
            let mut size: u64 = 0;
            let mut buffer = vec![0u8; 64 * 1024];
            loop {
                let n = input.read(&mut buffer)?;
                if n == 0 {
                    break;
                }
                size += n as u64;
                if size > MAX_ATTACHMENT_BYTES {
                    return Err(FileError::TooLarge);
                }
                hasher.update(&buffer[..n]);
                output.write_all(&buffer[..n])?;
            }
            if size == 0 {
                return Err(FileError::Empty);
            }
            output.sync_all()?;
            Ok(Imported { size: size as i64, sha256: hex(&hasher.finalize()) })
        })();
        match result {
            Ok(imported) => {
                fs::rename(&part, &target)?;
                Ok(imported)
            }
            Err(e) => {
                let _ = fs::remove_file(&part);
                Err(e)
            }
        }
    }

    /// Сохранить скачанное содержимое.
    pub fn write(&self, id: &str, content: &[u8]) -> io::Result<()> {
        let target = self.path(id).ok_or_else(|| io::Error::other("неверный id вложения"))?;
        fs::create_dir_all(&self.dir)?;
        let part = target.with_extension("part");
        {
            let mut output = File::create(&part)?;
            output.write_all(content)?;
            output.sync_all()?;
        }
        fs::rename(&part, &target)
    }

    pub fn read(&self, id: &str) -> io::Result<Vec<u8>> {
        let path = self.path(id).ok_or_else(|| io::Error::other("неверный id вложения"))?;
        fs::read(path)
    }

    pub fn remove(&self, id: &str) {
        if let Some(path) = self.path(id) {
            let _ = fs::remove_file(path);
        }
    }

    /// Убрать всё, чего нет в `keep`: файлы удалённых вложений и недописанные куски.
    pub fn retain(&self, keep: &std::collections::HashSet<String>) -> usize {
        let Ok(entries) = fs::read_dir(&self.dir) else { return 0 };
        let mut removed = 0;
        for entry in entries.flatten() {
            let name = entry.file_name().to_string_lossy().to_string();
            if !keep.contains(&name) && entry.path().is_file() {
                let _ = fs::remove_file(entry.path());
                removed += 1;
            }
        }
        removed
    }
}

/// Тип файла по расширению — для показа и для сервера.
pub fn mime_for(name: &str) -> &'static str {
    let ext = name.rsplit_once('.').map(|(_, e)| e.to_ascii_lowercase()).unwrap_or_default();
    match ext.as_str() {
        "pdf" => "application/pdf",
        "png" => "image/png",
        "jpg" | "jpeg" => "image/jpeg",
        "gif" => "image/gif",
        "webp" => "image/webp",
        "heic" => "image/heic",
        "bmp" => "image/bmp",
        "svg" => "image/svg+xml",
        "txt" | "log" => "text/plain",
        "md" => "text/markdown",
        "csv" => "text/csv",
        "json" => "application/json",
        "xml" => "application/xml",
        "zip" => "application/zip",
        "7z" => "application/x-7z-compressed",
        "rar" => "application/vnd.rar",
        "doc" => "application/msword",
        "docx" => "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
        "xls" => "application/vnd.ms-excel",
        "xlsx" => "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",
        "ppt" => "application/vnd.ms-powerpoint",
        "pptx" => "application/vnd.openxmlformats-officedocument.presentationml.presentation",
        "mp3" => "audio/mpeg",
        "wav" => "audio/wav",
        "ogg" => "audio/ogg",
        "mp4" => "video/mp4",
        "mov" => "video/quicktime",
        _ => "application/octet-stream",
    }
}

/// Имя файла для показа и сохранения: без пути и запрещённых в Windows символов.
pub fn clean_file_name(name: &str) -> String {
    let base = name.rsplit(['/', '\\']).next().unwrap_or(name);
    let cleaned: String = base
        .chars()
        .map(|c| if c.is_control() || "<>:\"/\\|?*".contains(c) { '_' } else { c })
        .collect();
    let trimmed = cleaned.trim().trim_end_matches(['.', ' ']).to_string();
    let limited = crate::model::take_chars(&trimmed, crate::model::MAX_FILENAME);
    if limited.is_empty() {
        "файл".to_string()
    } else {
        limited
    }
}

/// Файлы, которые не открываются двойным щелчком из программы: запустились бы
/// как программы. Их можно только сохранить в папку и посмотреть там.
pub fn is_executable(name: &str) -> bool {
    let ext = name.rsplit_once('.').map(|(_, e)| e.to_ascii_lowercase()).unwrap_or_default();
    matches!(
        ext.as_str(),
        "exe" | "com" | "bat" | "cmd" | "ps1" | "psm1" | "vbs" | "vbe" | "js" | "jse" | "wsf" | "wsh"
            | "msi" | "msp" | "scr" | "pif" | "lnk" | "hta" | "cpl" | "jar" | "reg" | "inf" | "url"
            | "appx" | "msix" | "application" | "gadget" | "scf"
    )
}

#[cfg(test)]
mod tests {
    use super::*;

    fn temp_dir(name: &str) -> PathBuf {
        let dir = std::env::temp_dir().join(format!("fmn-files-{name}-{}", std::process::id()));
        let _ = fs::remove_dir_all(&dir);
        dir
    }

    #[test]
    fn import_copies_and_fingerprints() {
        let dir = temp_dir("import");
        let files = Files::new(dir.join("attachments"));
        fs::create_dir_all(&dir).unwrap();
        let source = dir.join("схема.pdf");
        fs::write(&source, b"%PDF-1.7 test").unwrap();
        let imported = files.import("a1b2", &source).unwrap();
        assert_eq!(imported.size, 13);
        assert_eq!(imported.sha256, sha256_hex(b"%PDF-1.7 test"));
        assert_eq!(files.read("a1b2").unwrap(), b"%PDF-1.7 test");
        assert!(files.path("../evil").is_none() && files.path("a/b").is_none());
        let empty = dir.join("пусто.txt");
        fs::write(&empty, b"").unwrap();
        assert!(matches!(files.import("e1", &empty), Err(FileError::Empty)));
        assert!(!files.exists("e1"));
        let _ = fs::remove_dir_all(&dir);
    }

    #[test]
    fn names_and_types() {
        assert_eq!(mime_for("Отчёт.PDF"), "application/pdf");
        assert_eq!(mime_for("без расширения"), "application/octet-stream");
        assert_eq!(clean_file_name("C:\\Users\\a\\ко:нтракт?.docx"), "ко_нтракт_.docx");
        assert_eq!(clean_file_name("  .  "), "файл");
        assert!(is_executable("setup.EXE") && is_executable("скрипт.ps1"));
        assert!(!is_executable("фото.jpg"));
    }
}
