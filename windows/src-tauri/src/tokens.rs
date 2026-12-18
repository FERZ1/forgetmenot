//! Где лежит токен устройства.
//!
//! На Windows — в диспетчере учётных данных (Credential Manager): Windows
//! шифрует его ключом учётной записи пользователя, в файлах приложения токена
//! нет. На других системах (только сборка для проверок) — файл рядом с базой.

use std::path::PathBuf;

use fmn_core::account::TokenStore;

const SERVICE: &str = "forgetmenot";
const USER: &str = "device-token";

/// Хранилище секретов системы.
pub struct CredentialTokens;

impl TokenStore for CredentialTokens {
    fn load(&self) -> Option<String> {
        let entry = keyring::Entry::new(SERVICE, USER).ok()?;
        entry.get_password().ok().filter(|t| !t.is_empty())
    }

    fn save(&self, token: &str) -> Result<(), String> {
        keyring::Entry::new(SERVICE, USER)
            .and_then(|entry| entry.set_password(token))
            .map_err(|e| e.to_string())
    }

    fn clear(&self) {
        if let Ok(entry) = keyring::Entry::new(SERVICE, USER) {
            let _ = entry.delete_credential();
        }
    }
}

/// Файл с токеном — только для сборки на Linux, где нет диспетчера учётных данных.
pub struct FileTokens(pub PathBuf);

impl TokenStore for FileTokens {
    fn load(&self) -> Option<String> {
        std::fs::read_to_string(&self.0).ok().map(|t| t.trim().to_string()).filter(|t| !t.is_empty())
    }

    fn save(&self, token: &str) -> Result<(), String> {
        std::fs::write(&self.0, token).map_err(|e| e.to_string())?;
        #[cfg(unix)]
        {
            use std::os::unix::fs::PermissionsExt;
            let _ = std::fs::set_permissions(&self.0, std::fs::Permissions::from_mode(0o600));
        }
        Ok(())
    }

    fn clear(&self) {
        let _ = std::fs::remove_file(&self.0);
    }
}
