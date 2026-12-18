//! Два «устройства» с настоящим ядром против настоящего сервера.
//!
//! Нужен запущенный сервер с пользователями `arseny` и `second`:
//!   FMN_E2E_SERVER=http://127.0.0.1:8765 FMN_E2E_PASSWORD=… FMN_E2E_ENV=…/env.sh cargo test -p fmn-core --test sync_e2e
//! Без FMN_E2E_SERVER проверка пропускается.

use std::sync::Arc;

use chrono::NaiveTime;
use fmn_core::account::MemoryTokens;
use fmn_core::model::{Item, Priority, Status};
use fmn_core::reminders::QuietHours;
use fmn_core::store::Store;
use fmn_core::sync::SyncStatus;
use fmn_core::time::{now_ms, DAY, HOUR, MINUTE};
use fmn_core::Core;
use tokio::runtime::Handle;

fn device() -> Core {
    Core::with_store(Arc::new(Store::in_memory().unwrap()), Arc::new(MemoryTokens::default()), Handle::current())
}

fn get(c: &Core, id: &str) -> Option<Item> {
    c.repo.get(id).unwrap()
}

fn edit(c: &Core, id: &str, f: impl FnOnce(&mut Item)) {
    std::thread::sleep(std::time::Duration::from_millis(3));
    let mut item = get(c, id).unwrap();
    f(&mut item);
    item.updated_at = now_ms();
    c.repo.put(&item).unwrap();
}

fn dirty(c: &Core) -> i64 {
    c.unsent()
}

fn conflicts(c: &Core) -> Vec<String> {
    c.sync.conflicts().into_iter().map(|x| x.id).collect()
}

fn cli(args: &[&str]) {
    let env_file = std::env::var("FMN_E2E_ENV").expect("FMN_E2E_ENV");
    let mut cmd = std::process::Command::new("/tmp/claude-0/venv/bin/python");
    cmd.args(["-m", "fmn.cli"]).args(args).current_dir("/home/claude/fmn/server");
    for line in std::fs::read_to_string(env_file).unwrap().lines() {
        if let Some((k, v)) = line.trim_start_matches("export ").split_once('=') {
            cmd.env(k, v);
        }
    }
    let out = cmd.output().unwrap();
    assert!(out.status.success(), "{}", String::from_utf8_lossy(&out.stderr));
}

macro_rules! ok {
    ($cond:expr, $msg:expr) => {{
        assert!($cond, "FAIL: {}", $msg);
        println!("ok  {}", $msg);
    }};
}

#[tokio::test(flavor = "multi_thread", worker_threads = 4)]
async fn two_devices_against_real_server() {
    let Ok(server) = std::env::var("FMN_E2E_SERVER") else {
        eprintln!("FMN_E2E_SERVER не задан — проверка пропущена");
        return;
    };
    let password = std::env::var("FMN_E2E_PASSWORD").expect("FMN_E2E_PASSWORD");
    let pc = device();
    let phone = device();
    let deadline = (now_ms() / MINUTE) * MINUTE + DAY;

    // 0. Компьютер до входа: записи есть, тихие часы свои.
    let milk = pc.repo.create("Купить молоко", "", Some(deadline), Priority::Normal, &[60, 0], now_ms()).unwrap();
    let note = pc.repo.create("Идея без срока", "текст", None, Priority::Low, &[], now_ms()).unwrap();
    let custom = QuietHours { enabled: true, from: NaiveTime::from_hms_opt(22, 0, 0).unwrap(), to: NaiveTime::from_hms_opt(7, 0, 0).unwrap() };
    pc.settings.update(|s| s.quiet = custom.into());
    ok!(pc.sync.status() == SyncStatus::Off && dirty(&pc) == 2, "без входа: обмена нет, 2 записи ждут");

    // 1. Первый вход компьютера: всё на сервер, свои тихие часы — тоже.
    pc.sync.sign_in(&server, "arseny", &password, "Рабочий ПК").await.unwrap();
    ok!(matches!(pc.sync.status(), SyncStatus::Ok { .. }), "компьютер: на связи");
    ok!(pc.repo.raw(&milk.id).unwrap().unwrap().rev == 1 && dirty(&pc) == 0, "записи отправлены");

    // 2. Второе устройство получает записи и тихие часы.
    phone.sync.sign_in(&server, "ARSENY", &password, "Телефон").await.unwrap();
    ok!(get(&phone, &milk.id).map(|i| i.title) == Some("Купить молоко".into()), "второе устройство получило записи");
    ok!(phone.settings.get().quiet_hours() == custom, "и тихие часы компьютера");

    // 3. Разные поля — слияние.
    edit(&pc, &milk.id, |i| i.title = "Купить молоко 2 л".into());
    std::thread::sleep(std::time::Duration::from_millis(3));
    phone.repo.reschedule(&milk.id, deadline + 2 * HOUR, now_ms()).unwrap();
    pc.sync.sync_now().await;
    phone.sync.sync_now().await;
    pc.sync.sync_now().await;
    let (a, b) = (get(&pc, &milk.id).unwrap(), get(&phone, &milk.id).unwrap());
    ok!(a.title == "Купить молоко 2 л" && a.deadline_at == Some(deadline + 2 * HOUR), "компьютер: заголовок и срок слиты");
    ok!(b.title == a.title && b.deadline_at == a.deadline_at, "второе устройство: то же");
    ok!(conflicts(&pc).is_empty() && conflicts(&phone).is_empty(), "конфликтов нет");

    // 4. Одно поле по-разному — выбор; «оставить эту».
    edit(&pc, &milk.id, |i| i.title = "Вариант ПК".into());
    edit(&phone, &milk.id, |i| i.title = "Вариант телефона".into());
    phone.sync.sync_now().await;
    pc.sync.sync_now().await;
    ok!(conflicts(&pc) == vec![milk.id.clone()], "конфликт на компьютере");
    ok!(get(&pc, &milk.id).unwrap().title == "Вариант ПК", "до выбора своя версия цела");
    pc.sync.keep_mine(&milk.id).unwrap();
    pc.sync.sync_now().await;
    phone.sync.sync_now().await;
    ok!(get(&phone, &milk.id).unwrap().title == "Вариант ПК" && conflicts(&pc).is_empty(), "«оставить эту»: версия компьютера везде");

    // 5. «Взять с сервера».
    edit(&pc, &milk.id, |i| i.title = "П2".into());
    edit(&phone, &milk.id, |i| i.title = "Т2".into());
    phone.sync.sync_now().await;
    pc.sync.sync_now().await;
    pc.sync.take_server(&milk.id).unwrap();
    ok!(get(&pc, &milk.id).unwrap().title == "Т2" && !pc.repo.raw(&milk.id).unwrap().unwrap().dirty, "«взять с сервера»");

    // 6. Выполнено на телефоне.
    phone.repo.mark_done(&milk.id, now_ms()).unwrap();
    phone.sync.sync_now().await;
    pc.sync.sync_now().await;
    ok!(get(&pc, &milk.id).unwrap().status == Status::Done, "выполнено на телефоне → выполнено на компьютере");

    // 7. Корзина и удаление навсегда.
    phone.sync.sync_now().await;
    phone.repo.trash(&note.id, now_ms()).unwrap();
    phone.sync.sync_now().await;
    pc.sync.sync_now().await;
    ok!(get(&pc, &note.id).unwrap().in_trash(), "в корзине на телефоне → в корзине на компьютере");
    phone.repo.delete_forever(&note.id, now_ms()).unwrap();
    phone.sync.sync_now().await;
    pc.sync.sync_now().await;
    ok!(get(&pc, &note.id).is_none(), "удалено навсегда → исчезло с компьютера");

    // 8. Удалили там, а здесь правили — выбор; «вернуть».
    let call = pc.repo.create("Позвонить маме", "", None, Priority::Normal, &[], now_ms()).unwrap();
    pc.sync.sync_now().await;
    phone.sync.sync_now().await;
    phone.repo.delete_forever(&call.id, now_ms()).unwrap();
    phone.sync.sync_now().await;
    edit(&pc, &call.id, |i| i.title = "Позвонить маме вечером".into());
    pc.sync.sync_now().await;
    ok!(pc.sync.conflict_for(&call.id).is_some_and(|c| c.server_json.is_none()), "правка удалённой записи → «вернуть или удалить»");
    pc.sync.keep_mine(&call.id).unwrap();
    pc.sync.sync_now().await;
    phone.sync.sync_now().await;
    ok!(get(&phone, &call.id).map(|i| i.title) == Some("Позвонить маме вечером".into()), "«вернуть»: запись снова на телефоне");

    // 9. Тихие часы с телефона.
    let q = QuietHours { enabled: true, from: NaiveTime::from_hms_opt(23, 30, 0).unwrap(), to: NaiveTime::from_hms_opt(6, 45, 0).unwrap() };
    phone.settings.update(|s| s.quiet = q.into());
    phone.sync.quiet_changed_locally();
    phone.sync.sync_now().await;
    pc.sync.sync_now().await;
    ok!(pc.settings.get().quiet_hours() == q, "тихие часы телефона → на компьютере");

    // 10. Реакция на звонок и эхо.
    let task = pc.repo.create("Звонок", "", Some(deadline), Priority::High, &[15], now_ms()).unwrap();
    pc.sync.sync_now().await;
    phone.sync.sync_now().await;
    let fire_at = deadline - 15 * MINUTE;
    phone.sync.record_ack(&task.id, fire_at, 15, "done", None);
    phone.sync.sync_now().await;
    let session = pc.account.current().unwrap();
    let state = pc.sync.api().ack_state(&session, &task.id, fire_at).await.unwrap();
    ok!(state.answered_elsewhere(true), "компьютер видит ответ на звонок с телефона");

    // 11. Компьютер отключили: «нужен вход», после входа всё на месте.
    let pc_device = pc.account.current().unwrap().state.device_id;
    ok!(phone.sync.revoke_device(&pc_device).await, "отключение устройства");
    ok!(pc.sync.sync_now().await == SyncStatus::NeedsLogin, "отключённый компьютер: нужен вход");
    edit(&pc, &task.id, |i| i.body = "правка без связи".into());
    ok!(pc.sync.sync_now().await == SyncStatus::NeedsLogin, "без входа на сервер не стучится");
    let rev_before = pc.repo.raw(&task.id).unwrap().unwrap().rev;
    pc.sync.sign_in(&server, "arseny", &password, "Рабочий ПК").await.unwrap();
    ok!(pc.repo.raw(&task.id).unwrap().unwrap().rev > rev_before && dirty(&pc) == 0, "та же учётка: сверки целы, правка ушла");

    // 12. Сервер восстановили из копии: выгрузка заново без перезаписи.
    cli(&["reset-sync"]);
    edit(&pc, &task.id, |i| i.title = "Звонок после сброса".into());
    pc.sync.sync_now().await;
    ok!(conflicts(&pc) == vec![task.id.clone()], "сброс: на выбор только разошедшаяся запись");
    pc.sync.keep_mine(&task.id).unwrap();
    pc.sync.sync_now().await;
    phone.sync.sync_now().await;
    ok!(conflicts(&phone) == vec![task.id.clone()], "телефон со старой версией не затирает свежую");
    phone.sync.take_server(&task.id).unwrap();
    phone.sync.sync_now().await;
    ok!(get(&phone, &task.id).unwrap().title == "Звонок после сброса", "телефон взял свежую версию");

    // 13. Выход.
    let count = pc.repo.items().unwrap().len();
    pc.sync.sign_out().await;
    ok!(pc.sync.status() == SyncStatus::Off && pc.repo.items().unwrap().len() == count, "выход: задачи на месте, обмена нет");

    // 14. Другая учётная запись: записи уходят туда с новыми id.
    let titles: Vec<String> = pc.repo.items().unwrap().into_iter().map(|i| i.title).collect();
    pc.sync.sign_in(&server, "second", &password, "Рабочий ПК").await.unwrap();
    let after = pc.repo.items().unwrap();
    ok!(titles.iter().all(|t| after.iter().any(|i| &i.title == t)) && dirty(&pc) == 0, "другая учётка: записи выгружены туда");
    ok!(after.iter().all(|i| i.id != task.id), "занятые id заменены новыми");
}
