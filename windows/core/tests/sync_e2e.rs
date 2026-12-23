//! Два «устройства» с настоящим ядром против настоящего сервера.
//!
//! Нужен запущенный сервер с пользователями `arseny` и `second`:
//!   FMN_E2E_SERVER=http://127.0.0.1:8765 FMN_E2E_PASSWORD=… FMN_E2E_ENV=…/env.sh cargo test -p fmn-core --test sync_e2e
//! Без FMN_E2E_SERVER проверка пропускается.

use std::sync::Arc;

use chrono::NaiveTime;
use fmn_core::account::MemoryTokens;
use fmn_core::model::{AiRequest, Alert, Content, Item, Money, Priority, ServerInfo, Status};
use fmn_core::protocol::AiProviderChange;
use fmn_core::reminders::QuietHours;
use fmn_core::repeat::{Freq, Repeat};
use fmn_core::store::Store;
use fmn_core::sync::{LoginProblem, SyncStatus};
use fmn_core::time::{now_ms, DAY, HOUR, MINUTE};
use fmn_core::Core;
use tokio::runtime::Handle;

fn device() -> Core {
    let files = std::env::temp_dir().join(format!("fmn-e2e-files-{}", uuid::Uuid::new_v4()));
    Core::with_store(Arc::new(Store::in_memory().unwrap()), files, Arc::new(MemoryTokens::default()), Handle::current())
}

fn none() -> Content {
    Content::default()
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
    cli_out(args);
}

/// Команда сервера; возвращает то, что она напечатала.
fn cli_out(args: &[&str]) -> String {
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
    String::from_utf8_lossy(&out.stdout).into_owned()
}

/// Подпись обновления в том виде, в каком её кладёт рядом с установщиком tauri build:
/// base64 от четырёх строк minisign (вид — настоящий, ключ — проверочный).
const RELEASE_SIGNATURE: &str = "dW50cnVzdGVkIGNvbW1lbnQ6IHNpZ25hdHVyZSBmcm9tIHRhdXJpIHNlY3JldCBrZXkKUlVUWDVxWnZkUFNlcFBGMnpzanZQL0wvVFF0QkxSbldSdmFxKzRvbUsxVUV1Z3RRcC9VU3JHaUkxdjc2MnNEeTNpZDNhb3I3YlJDOUVUeWVvdDZsTUhIcldvWjVoalVNMVFjPQp0cnVzdGVkIGNvbW1lbnQ6IHRpbWVzdGFtcDoxNzkxNjQ5MDUxCWZpbGU6Zm9yZ2V0bWVub3RfOTkuMC4wX3g2NC1zZXR1cC5leGUJdmVyc2lvbjo5OS4wLjAKRERxMkNMT0VsNWNRbUMyZUpSSGxuWlBWVmlPWnN1MUNqcFBLUW9laTRBL1hCZmtEcUdPMEIrUU1yY3JIZ0VRNXFWM21uZTc1dGRGV2hKcHFVWGg5QUE9PQo=";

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
    let milk = pc.repo.create("Купить молоко", "", Some(deadline), Priority::Normal, &[60, 0], &none(), now_ms()).unwrap();
    let note = pc.repo.create("Идея без срока", "текст", None, Priority::Low, &[], &none(), now_ms()).unwrap();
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
    let call = pc.repo.create("Позвонить маме", "", None, Priority::Normal, &[], &none(), now_ms()).unwrap();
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
    let task = pc.repo.create("Звонок", "", Some(deadline), Priority::High, &[15], &none(), now_ms()).unwrap();
    pc.sync.sync_now().await;
    phone.sync.sync_now().await;
    let fire_at = deadline - 15 * MINUTE;
    phone.sync.record_ack(&task.id, fire_at, 15, "done", None);
    phone.sync.sync_now().await;
    let session = pc.account.current().unwrap();
    let state = pc.sync.api().ack_state(&session, &task.id, fire_at).await.unwrap();
    ok!(state.answered_elsewhere(true), "компьютер видит ответ на звонок с телефона");

    // 10а. Категории: заведённая на компьютере — у телефона, вместе с записью в ней.
    // Имена со своей меткой: сервер проверок помнит категории прошлых прогонов.
    let run = uuid::Uuid::new_v4().to_string()[..6].to_string();
    let shop = pc.repo.create_category(&format!("Магазин {run}"), "#D9A422").unwrap();
    let build = pc.repo.create("Собрать ПК Иванову", "", Some(deadline), Priority::High, &[60],
        &Content { category_ids: vec![shop.id.clone()], tags: vec!["ПК".into()], ..none() }, now_ms()).unwrap();
    pc.sync.sync_now().await;
    phone.sync.sync_now().await;
    ok!(phone.repo.categories().unwrap().iter().any(|c| c.id == shop.id && c.name == shop.name && c.color == "#D9A422"),
        "категория компьютера — на телефоне");
    ok!(get(&phone, &build.id).unwrap().content.category_ids == vec![shop.id.clone()], "запись приехала в своей категории");

    // 10б. Та же категория, заведённая на телефоне без сверки, — становится одной.
    let dup = phone.repo.create_category(&format!("Работа {run}"), "#2F5FC4").unwrap();
    let pc_work = pc.repo.create_category(&format!("работа {run}"), "#8FB4E8").unwrap();
    let report = phone.repo.create("Отчёт по заявкам", "", None, Priority::Normal, &[],
        &Content { category_ids: vec![dup.id.clone()], ..none() }, now_ms()).unwrap();
    pc.sync.sync_now().await;
    phone.sync.sync_now().await;
    let phone_cats = phone.repo.categories().unwrap();
    ok!(phone_cats.iter().filter(|c| c.name.to_lowercase() == format!("работа {run}")).count() == 1
        && phone_cats.iter().any(|c| c.id == pc_work.id), "повтор категории слит в одну");
    ok!(get(&phone, &report.id).unwrap().content.category_ids == vec![pc_work.id.clone()], "запись переехала в существующую");
    pc.sync.sync_now().await;
    ok!(get(&pc, &report.id).unwrap().content.category_ids == vec![pc_work.id.clone()], "и на компьютере она там же");

    // 10в. Чек-лист: отмечено на телефоне, переписано на компьютере — сходится.
    let mem = pc.repo.check_add(&build.id, "Память").unwrap().unwrap();
    let psu = pc.repo.check_add(&build.id, "Блок питания").unwrap().unwrap();
    pc.sync.sync_now().await;
    phone.sync.sync_now().await;
    phone.repo.check_set(&build.id, &mem.id, None, Some(true)).unwrap();
    pc.repo.check_set(&build.id, &psu.id, Some("Блок питания 750 Вт"), None).unwrap();
    phone.sync.sync_now().await;
    pc.sync.sync_now().await;
    phone.sync.sync_now().await;
    let checks = |c: &Core| -> Vec<(String, bool)> {
        get(c, &build.id).unwrap().content.checklist.into_iter().map(|e| (e.text, e.done)).collect()
    };
    let expected = vec![("Память".to_string(), true), ("Блок питания 750 Вт".to_string(), false)];
    ok!(checks(&pc) == expected && checks(&phone) == expected && conflicts(&pc).is_empty(), "чек-лист слит с двух устройств");

    // 10г. Теги с двух сторон объединяются.
    edit(&phone, &build.id, |i| i.content.tags.push("клиент".into()));
    phone.sync.sync_now().await;
    pc.sync.sync_now().await;
    let mut tags = get(&pc, &build.id).unwrap().content.tags;
    tags.sort();
    ok!(tags == vec!["ПК".to_string(), "клиент".to_string()], "теги объединены");

    // 10д. Вложение: добавлено на компьютере — скачивается на телефоне.
    let source = std::env::temp_dir().join(format!("fmn-e2e-{}-схема.pdf", uuid::Uuid::new_v4()));
    let bytes: Vec<u8> = (0..150_000u32).map(|i| (i % 251) as u8).collect();
    std::fs::write(&source, &bytes).unwrap();
    let file = pc.repo.attach(&build.id, &source).unwrap();
    pc.sync.sync_now().await;
    pc.sync.sync_now().await;
    phone.sync.sync_now().await;
    let on_phone = get(&phone, &build.id).unwrap().content.attachments;
    ok!(on_phone.len() == 1 && on_phone[0].uploaded && on_phone[0].size == bytes.len() as i64, "описание и «загружено» — на телефоне");
    let path = phone.sync.fetch_attachment(&build.id, &file.id).await.unwrap();
    ok!(std::fs::read(&path).unwrap() == bytes, "телефон скачал тот же файл");

    // 10е. Убрано на телефоне — уходит и с компьютера, вместе с файлом.
    phone.repo.detach(&build.id, &file.id).unwrap();
    phone.sync.sync_now().await;
    pc.sync.sync_now().await;
    ok!(get(&pc, &build.id).unwrap().content.attachments.is_empty() && pc.repo.local_file(&file.id).is_none(),
        "вложение убрано везде, файл стёрт");

    // 10ж. Категорию удалили на телефоне — у компьютера её нет, записи без неё.
    phone.repo.delete_category(&shop.id).unwrap();
    phone.sync.sync_now().await;
    pc.sync.sync_now().await;
    ok!(pc.repo.categories().unwrap().iter().all(|c| c.id != shop.id)
        && get(&pc, &build.id).unwrap().content.category_ids.is_empty(), "удалённая категория пропала, записи на месте");
    let _ = std::fs::remove_file(&source);

    // 10з. Переход со старой версии программы: она не хранила содержимое записей,
    // а база (версия сервера) с ним есть. Правка после обновления не должна его стереть,
    // а само содержимое — вернуться и на это устройство.
    phone.sync.sync_now().await;
    pc.repo.check_add(&build.id, "Кулер").unwrap();
    pc.sync.sync_now().await;
    phone.sync.sync_now().await;
    let mut old = phone.repo.raw(&build.id).unwrap().unwrap();
    ok!(old.item.content.checklist.len() == 3, "до перехода: чек-лист из трёх пунктов на телефоне");
    old.item.content = none();
    phone.store.upsert(&old).unwrap();
    for key in ["content_from_bases", "content_refresh", "content_ready"] {
        phone.store.kv_del(key).unwrap();
    }
    edit(&phone, &build.id, |i| i.title = "Собрать ПК Иванову (срочно)".into());
    phone.sync.sync_now().await;
    pc.sync.sync_now().await;
    let texts = |c: &Core| -> Vec<String> { get(c, &build.id).unwrap().content.checklist.into_iter().map(|e| e.text).collect() };
    ok!(texts(&pc).len() == 3 && texts(&pc).contains(&"Кулер".to_string()), "правка после перехода не стёрла чек-лист");
    ok!(texts(&phone) == texts(&pc) && get(&pc, &build.id).unwrap().title.ends_with("(срочно)"), "содержимое вернулось, правка дошла");
    ok!(phone.account.content_ready(), "перекачка после перехода закончена");

    // 10и. Повтор: заведён на телефоне — тот же на компьютере; «Готово» на компьютере —
    // срок переехал на следующий раз и на телефоне, в истории «сделано».
    let first = (now_ms() / MINUTE) * MINUTE + 2 * HOUR;
    let rule = Repeat { freq: Freq::Day, every: 1, days: vec![], anchor: first };
    let backups = Content { repeat: Some(rule.clone()), ..none() };
    let backup = phone.repo.create("Проверить бэкапы", "", Some(first), Priority::Normal, &[60, 0], &backups, now_ms()).unwrap();
    phone.sync.sync_now().await;
    pc.sync.sync_now().await;
    ok!(get(&pc, &backup.id).unwrap().content.repeat == Some(rule.cleaned()), "повтор доехал до компьютера");
    pc.repo.mark_done(&backup.id, now_ms()).unwrap();
    pc.sync.sync_now().await;
    phone.sync.sync_now().await;
    let on_phone = get(&phone, &backup.id).unwrap();
    ok!(on_phone.deadline_at == Some(first + DAY) && on_phone.is_open(), "«Готово» на компьютере: срок переехал на завтра и на телефоне");
    ok!(on_phone.content.history.len() == 1 && on_phone.content.history[0].done, "в истории — «сделано»");

    // 10к. Переход с версии без повторов: она их не хранила. Правка сразу после
    // обновления не стирает повтор на сервере, а сам он возвращается и сюда.
    let mut old = phone.repo.raw(&backup.id).unwrap().unwrap();
    old.item.content.repeat = None;
    old.item.content.history.clear();
    phone.store.upsert(&old).unwrap();
    phone.store.kv_set("content_version", "4").unwrap();
    edit(&phone, &backup.id, |i| i.body = "и логи".into());
    phone.sync.sync_now().await;
    pc.sync.sync_now().await;
    let on_pc = get(&pc, &backup.id).unwrap();
    ok!(on_pc.content.repeat.is_some() && on_pc.body == "и логи", "правка после перехода не стёрла повтор");
    let back = get(&phone, &backup.id).unwrap();
    ok!(back.content.repeat == on_pc.content.repeat && back.content.history.len() == 1, "повтор и история вернулись на телефон");
    ok!(phone.account.content_version() == fmn_core::account::CONTENT_VERSION && phone.account.content_ready(),
        "перекачка после перехода на этап 5 закончена");

    // 10л. Платёж (этап 6): сумма и «уведомлением» доехали до компьютера; «Оплачено»
    // на компьютере — срок на следующий месяц, трата с суммой и ссылкой на платёж
    // доезжает до телефона; «Отменить» убирает трату и там.
    let due = (now_ms() / MINUTE) * MINUTE + 3 * DAY;
    let vps = Money { amount: 59000, currency: "RUB".into(), category: "server".into(), of: None };
    let monthly = Repeat { freq: Freq::Month, every: 1, days: vec![], anchor: due };
    let paying = Content { money: Some(vps.clone()), alert: Alert::Quiet, repeat: Some(monthly), ..none() };
    let payment = phone.repo.create("VPS Timeweb", "", Some(due), Priority::Normal, &[4320, 1440, 0], &paying, now_ms()).unwrap();
    phone.sync.sync_now().await;
    pc.sync.sync_now().await;
    let on_pc = get(&pc, &payment.id).unwrap();
    ok!(on_pc.content.money == Some(vps.clone()) && on_pc.content.alert == Alert::Quiet, "сумма и «уведомлением» доехали до компьютера");
    let paid = pc.repo.complete(&payment.id, now_ms()).unwrap().unwrap();
    pc.sync.sync_now().await;
    phone.sync.sync_now().await;
    let expense_id = paid.expense.clone().unwrap();
    let expense = get(&phone, &expense_id);
    ok!(expense.as_ref().is_some_and(|e| e.status == Status::Done && e.content.money.as_ref().and_then(|m| m.of.clone()) == Some(payment.id.clone())),
        "«Оплачено»: трата доехала до телефона");
    ok!(get(&phone, &payment.id).unwrap().deadline_at > Some(due), "срок платежа переехал на следующий месяц");
    pc.repo.undo_complete(&paid.before, paid.expense.as_deref(), now_ms()).unwrap();
    pc.sync.sync_now().await;
    phone.sync.sync_now().await;
    ok!(get(&phone, &expense_id).is_none() && get(&phone, &payment.id).unwrap().deadline_at == Some(due),
        "«Отменить»: трата исчезла и на телефоне, срок вернулся");

    // 10м. Переход с версии без сумм: она их не хранила. Правка сразу после обновления
    // не стирает сумму на сервере, а сама сумма возвращается и сюда.
    let mut old = phone.repo.raw(&payment.id).unwrap().unwrap();
    old.item.content.money = None;
    old.item.content.alert = Alert::Ring;
    phone.store.upsert(&old).unwrap();
    phone.store.kv_set("content_version", "5").unwrap();
    edit(&phone, &payment.id, |i| i.body = "тариф на 2 ядра".into());
    phone.sync.sync_now().await;
    pc.sync.sync_now().await;
    let on_pc = get(&pc, &payment.id).unwrap();
    ok!(on_pc.content.money == Some(vps.clone()) && on_pc.body == "тариф на 2 ядра", "правка после перехода не стёрла сумму");
    let back = get(&phone, &payment.id).unwrap();
    ok!(back.content.money == Some(vps) && back.content.alert == Alert::Quiet, "сумма и способ напоминания вернулись на телефон");
    ok!(phone.account.content_version() == fmn_core::account::CONTENT_VERSION && phone.account.content_ready(),
        "перекачка после перехода на этап 6 закончена");

    // 10н. Запрос к ИИ (этап 7): владелец включил ИИ, свой сервер настроен в программе
    // (ключ назад не приходит); запрос с телефона встал в очередь, и запрос вместе с
    // его состоянием доехал до компьютера. Правка без смены текста — тот же запрос.
    cli(&["ai-disable", "arseny"]);
    let off = pc.sync.ai_state().await.unwrap();
    ok!(!off.enabled && off.providers.is_empty(), "ИИ выключен, пока владелец не включит");
    cli(&["ai-enable", "arseny"]);
    let home = AiProviderChange {
        base_url: Some("https://ai.example.com/v1".into()),
        model: Some("qwen4-notes".into()),
        key: Some("e2e-key-0123456789".into()),
        ..Default::default()
    };
    let state = pc.sync.ai_provider("home", &home).await.unwrap();
    ok!(state.enabled && state.providers.iter().any(|p| p.id == "home" && p.key_set && p.ready),
        "свой сервер ИИ настроен");
    let asking = Content {
        ai: Some(AiRequest { prompt: "Подбери блок питания".into(), provider: None, id: String::new(), at: 0,
                             mode: "standard".into() }),
        ..none()
    };
    let question = phone.repo.create("Собрать ПК Петрову", "", None, Priority::Normal, &[], &asking, now_ms()).unwrap();
    let asked = question.content.ai.clone().unwrap();
    phone.sync.sync_now().await;
    let mine = get(&phone, &question.id).unwrap();
    ok!(mine.content.ai_result.as_ref().is_some_and(|r| r.status == "queued" && r.request_id == asked.id),
        "запрос в очереди — телефон знает об этом сразу");
    pc.sync.sync_now().await;
    let on_pc = get(&pc, &question.id).unwrap();
    ok!(on_pc.content.ai.as_ref().map(|a| a.prompt.as_str()) == Some("Подбери блок питания")
        && on_pc.content.ai_result.as_ref().is_some_and(|r| r.status == "queued"),
        "запрос и его состояние доехали до компьютера");
    edit(&pc, &question.id, |i| i.body = "бюджет 150 тысяч".into());
    pc.sync.sync_now().await;
    ok!(get(&pc, &question.id).unwrap().content.ai.map(|a| a.id) == Some(asked.id.clone()),
        "правка без смены текста — тот же запрос");

    // 10о. Переход с версии без ИИ: правка сразу после обновления не стирает запрос.
    let mut old = phone.repo.raw(&question.id).unwrap().unwrap();
    old.item.content.ai = None;
    old.item.content.ai_result = None;
    phone.store.upsert(&old).unwrap();
    phone.store.kv_set("content_version", "6").unwrap();
    edit(&phone, &question.id, |i| i.title = "Собрать ПК Петрову к пятнице".into());
    phone.sync.sync_now().await;
    pc.sync.sync_now().await;
    let on_pc = get(&pc, &question.id).unwrap();
    ok!(on_pc.title == "Собрать ПК Петрову к пятнице" && on_pc.content.ai.as_ref().map(|a| &a.id) == Some(&asked.id),
        "правка после перехода не стёрла запрос к ИИ");
    let back = get(&phone, &question.id).unwrap();
    ok!(back.content.ai.map(|a| a.id) == Some(asked.id) && back.content.ai_result.is_some(),
        "запрос и его состояние вернулись на телефон");

    // 10п. Сервер (этап 8): платёж становится сервером той же записью — без дублей;
    // поля сервера доезжают до компьютера, правка IP на компьютере — до телефона,
    // «Оплачено» оставляет сервер сервером, а трата сервером не становится.
    let node = ServerInfo {
        group: "ВПН".into(),
        hosting: "Hostoff".into(),
        location: "Нидерланды".into(),
        ip: "203.0.113.10".into(),
        specs: "2 CPU / 4 RAM / 60 SSD".into(),
        panel: "https://my.hostoff.example/servers/42".into(),
    };
    edit(&phone, &payment.id, |i| i.content.server = Some(node.clone()));
    phone.sync.sync_now().await;
    pc.sync.sync_now().await;
    let on_pc = get(&pc, &payment.id).unwrap();
    ok!(on_pc.content.server.as_ref() == Some(&node) && on_pc.content.money.is_some(), "платёж стал сервером и доехал до компьютера");
    edit(&pc, &payment.id, |i| i.content.server.as_mut().unwrap().ip = "203.0.113.12".into());
    pc.sync.sync_now().await;
    phone.sync.sync_now().await;
    ok!(get(&phone, &payment.id).unwrap().content.server.map(|s| s.ip) == Some("203.0.113.12".into()),
        "правка сервера на компьютере доехала до телефона");
    let paid = phone.repo.complete(&payment.id, now_ms()).unwrap().unwrap();
    phone.sync.sync_now().await;
    pc.sync.sync_now().await;
    let expense = get(&pc, paid.expense.as_deref().unwrap()).unwrap();
    ok!(get(&pc, &payment.id).unwrap().content.server.is_some() && expense.content.server.is_none(),
        "«Оплачено» у сервера: сервер остался, трата — не сервер");

    // 10р. Переход с версии без серверов: правка сразу после обновления не стирает сервер.
    let mut old = phone.repo.raw(&payment.id).unwrap().unwrap();
    old.item.content.server = None;
    phone.store.upsert(&old).unwrap();
    phone.store.kv_set("content_version", "7").unwrap();
    edit(&phone, &payment.id, |i| i.body = "нода для друзей".into());
    phone.sync.sync_now().await;
    pc.sync.sync_now().await;
    let on_pc = get(&pc, &payment.id).unwrap();
    ok!(on_pc.body == "нода для друзей" && on_pc.content.server.is_some(), "правка после перехода не стёрла сервер");
    ok!(get(&phone, &payment.id).unwrap().content.server.is_some(), "сервер вернулся на телефон");

    // 10с. Глубокий анализ (0.8.1): режим едет вместе с запросом, смена режима — новый
    // запрос, а правка сразу после перехода с версии без режима его не сбрасывает.
    let before = get(&pc, &question.id).unwrap().content.ai.unwrap();
    edit(&pc, &question.id, |i| i.content.ai.as_mut().unwrap().mode = "deep".into());
    pc.sync.sync_now().await;
    phone.sync.sync_now().await;
    let deep = get(&phone, &question.id).unwrap().content.ai.unwrap();
    ok!(deep.mode == "deep" && deep.id != before.id && deep.prompt == before.prompt,
        "глубокий анализ — новый запрос, и он доехал до телефона");
    let mut old = phone.repo.raw(&question.id).unwrap().unwrap();
    old.item.content.ai.as_mut().unwrap().mode = "standard".into();
    phone.store.upsert(&old).unwrap();
    phone.store.kv_set("content_version", "8").unwrap();
    edit(&phone, &question.id, |i| i.body = "бюджет 170 тысяч".into());
    phone.sync.sync_now().await;
    pc.sync.sync_now().await;
    let on_pc = get(&pc, &question.id).unwrap();
    ok!(on_pc.body == "бюджет 170 тысяч" && on_pc.content.ai.as_ref().is_some_and(|a| a.mode == "deep" && a.id == deep.id),
        "правка после перехода не сбросила глубокий анализ");
    ok!(get(&phone, &question.id).unwrap().content.ai.is_some_and(|a| a.mode == "deep"),
        "глубокий анализ вернулся на телефон");

    // 10т. Обновление по кнопке (0.9.0): GitHub Actions выкладывает сборку с токеном
    // выкладки, программа видит на сервере версию новее своей. Чужим токеном не выложить.
    let printed = cli_out(&["release-token"]);
    let release_token = printed
        .lines()
        .map(str::trim)
        .find(|l| l.len() >= 40 && !l.contains(' '))
        .expect("токен выкладки")
        .to_string();
    let upload = |token: String| {
        let url = format!("{server}/api/v1/releases/windows?version=99.0.0&build=9999&notes=e2e");
        async move {
            reqwest::Client::new()
                .put(url)
                .bearer_auth(token)
                .header("X-Fmn-Signature", RELEASE_SIGNATURE)
                .body(b"MZ\x90\x00 e2e installer".to_vec())
                .send()
                .await
                .unwrap()
                .status()
                .as_u16()
        }
    };
    let device_token = pc.account.current().unwrap().token;
    ok!(upload(device_token).await == 401, "токеном устройства сборку не выложить");
    ok!(upload(release_token).await == 201, "сборка выложена с токеном выкладки");
    let release = pc.sync.latest_release().await.unwrap().expect("выпуск");
    ok!(release.version == "99.0.0" && release.build == 9999 && release.notes == "e2e"
        && release.url.ends_with("/api/v1/updates/windows/9999"), "программа видит выпуск на сервере");
    ok!(fmn_core::protocol::newer_version(env!("CARGO_PKG_VERSION"), &release.version), "и он новее этой версии");
    cli(&["release-token", "--revoke"]);

    // 10у. Закрепление (0.10.0): отметка едет на другие устройства; снятие на одном и
    // правка на другом — не конфликт; переход с версии без закрепления его не снимает.
    let pin = pc.repo.create("Продлить домен", "", Some(deadline), Priority::Normal, &[0], &none(), now_ms()).unwrap();
    pc.repo.set_pinned(&pin.id, true, now_ms()).unwrap();
    pc.sync.sync_now().await;
    phone.sync.sync_now().await;
    ok!(get(&phone, &pin.id).unwrap().content.pinned, "закрепление доехало до телефона");
    let mut old = phone.repo.raw(&pin.id).unwrap().unwrap();
    old.item.content.pinned = false;
    phone.store.upsert(&old).unwrap();
    phone.store.kv_set("content_version", "9").unwrap();
    edit(&phone, &pin.id, |i| i.body = "до 1 февраля".into());
    phone.sync.sync_now().await;
    pc.sync.sync_now().await;
    let on_pc = get(&pc, &pin.id).unwrap();
    ok!(on_pc.body == "до 1 февраля" && on_pc.content.pinned, "правка после перехода не сняла закрепление");
    ok!(get(&phone, &pin.id).unwrap().content.pinned, "закрепление вернулось на телефон");
    phone.repo.set_pinned(&pin.id, false, now_ms()).unwrap();
    edit(&pc, &pin.id, |i| i.title = "Продлить домен programulsky.com".into());
    phone.sync.sync_now().await;
    pc.sync.sync_now().await;
    phone.sync.sync_now().await;
    let (on_pc, on_phone) = (get(&pc, &pin.id).unwrap(), get(&phone, &pin.id).unwrap());
    ok!(conflicts(&pc).is_empty() && conflicts(&phone).is_empty(), "снятие на телефоне и правка на компьютере — без конфликта");
    ok!(!on_pc.content.pinned && !on_phone.content.pinned && on_phone.title == "Продлить домен programulsky.com",
        "снятие и правка сошлись на обоих");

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
    ok!(!pc.account.show_welcome(), "после выхода стартовый экран не возвращается");

    // 14. Другая учётная запись: записи уходят туда с новыми id.
    let titles: Vec<String> = pc.repo.items().unwrap().into_iter().map(|i| i.title).collect();
    pc.sync.sign_in(&server, "second", &password, "Рабочий ПК").await.unwrap();
    let after = pc.repo.items().unwrap();
    ok!(titles.iter().all(|t| after.iter().any(|i| &i.title == t)) && dirty(&pc) == 0, "другая учётка: записи выгружены туда");
    ok!(after.iter().all(|i| i.id != task.id), "занятые id заменены новыми");

    // 15. Регистрация из приложения (0.5.1): новый пользователь — и сразу вход; то, что
    // уже было на компьютере, уезжает к нему. Пароль — тот же, что у проверочных учёток.
    let newcomer = device();
    let before = newcomer.repo.create("Запись до регистрации", "", Some(deadline), Priority::Normal, &[0], &none(), now_ms()).unwrap();
    ok!(newcomer.account.show_welcome(), "до входа — стартовый экран");
    let login = format!("app{}", &uuid::Uuid::new_v4().simple().to_string()[..8]);
    newcomer.sync.sign_up(&server, &login, &password, "Новый ноутбук").await.unwrap();
    ok!(matches!(newcomer.sync.status(), SyncStatus::Ok { .. }) && !newcomer.account.show_welcome() && dirty(&newcomer) == 0,
        "регистрация: сразу вошёл, записи отправлены");
    let other = device();
    ok!(other.sync.sign_up(&server, &login.to_uppercase(), &password, "Второй").await == Err(LoginProblem::LoginTaken),
        "занятый логин без учёта регистра — «логин занят»");
    other.sync.sign_in(&server, &login, &password, "Второй").await.unwrap();
    ok!(get(&other, &before.id).map(|i| i.title) == Some("Запись до регистрации".into()), "второе устройство нового пользователя получило записи");
    ok!(get(&other, &task.id).is_none(), "чужих записей у нового пользователя нет");

    // 16. «Пока без сервера» — стартовый экран больше не показывается.
    let offline = device();
    offline.account.skip_welcome();
    ok!(!offline.account.show_welcome(), "«пока без сервера»: стартового экрана больше нет");
}
