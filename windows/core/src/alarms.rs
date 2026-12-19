//! Когда звонить на компьютере.
//!
//! Компьютер, в отличие от телефона, засыпает, выключается и просыпается
//! когда угодно. Поэтому расписание проверяется по часам: всё, что должно
//! было прозвенеть с прошлой проверки, звенит сейчас — если опоздание не
//! больше десяти минут. Пропущенное за ночь выключенного компьютера не
//! звонит пачкой утром: просроченные задачи и так горят красным в списке.

use std::sync::Arc;

use crate::model::Item;
use crate::reminders::{self, Fire, QuietHours};
use crate::store::Store;
use crate::time::MINUTE;

/// Насколько поздно ещё имеет смысл звонить.
pub const GRACE: i64 = 10 * MINUTE;

const K_LAST_SCAN: &str = "alarms_last_scan";

#[derive(Clone, Debug, PartialEq)]
pub struct DueFire {
    pub item: Item,
    pub fire: Fire,
}

pub struct Alarms {
    store: Arc<Store>,
}

impl Alarms {
    pub fn new(store: Arc<Store>) -> Alarms {
        Alarms { store }
    }

    fn last_scan(&self) -> Option<i64> {
        self.store.kv_get(K_LAST_SCAN).ok().flatten().and_then(|v| v.parse().ok())
    }

    /// Что звенит сейчас и когда следующая проверка. Запоминает момент проверки,
    /// поэтому одно срабатывание звенит один раз — даже после перезапуска.
    pub fn scan(&self, items: &[Item], quiet: &QuietHours, now: i64) -> (Vec<DueFire>, Option<i64>) {
        let since = self.last_scan().filter(|&t| t <= now).unwrap_or(now);
        let (due, next) = plan(items, quiet, since, now);
        if let Err(e) = self.store.kv_set(K_LAST_SCAN, &now.to_string()) {
            log::warn!("момент проверки будильников не записался: {e}");
        }
        (due, next)
    }
}

/// Срабатывания в (since, now] — звенят, если опоздали не больше [`GRACE`];
/// и ближайшее будущее срабатывание после now.
pub fn plan(items: &[Item], quiet: &QuietHours, since: i64, now: i64) -> (Vec<DueFire>, Option<i64>) {
    let mut due = Vec::new();
    let mut next: Option<i64> = None;
    for item in items {
        for fire in reminders::upcoming(item, since, quiet) {
            if fire.at <= now {
                if now - fire.at <= GRACE {
                    due.push(DueFire { item: item.clone(), fire });
                }
            } else {
                next = Some(next.map_or(fire.at, |n| n.min(fire.at)));
                break;
            }
        }
    }
    // Одна задача — один звонок за раз: из пачки по одной задаче берётся последнее срабатывание.
    due.sort_by_key(|d| d.fire.at);
    let mut seen = std::collections::HashSet::new();
    let mut latest_first: Vec<DueFire> = due.into_iter().rev().filter(|d| seen.insert(d.item.id.clone())).collect();
    latest_first.reverse();
    (latest_first, next)
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::model::{Priority, Status};
    use crate::reminders::FireKind;
    use crate::time::parse_iso;

    fn t(s: &str) -> i64 {
        parse_iso(s).unwrap()
    }

    fn task(id: &str, deadline: &str, reminders: &[i32]) -> Item {
        Item {
            id: id.into(),
            title: id.into(),
            body: String::new(),
            deadline_at: Some(t(deadline)),
            status: Status::Planned,
            priority: Priority::Normal,
            reminders: reminders.to_vec(),
            created_at: t("2026-12-17T00:00:00Z"),
            updated_at: t("2026-12-17T00:00:00Z"),
            completed_at: None,
            deleted_at: None,
            snooze_at: None,
            content: Default::default(),
        }
    }

    #[test]
    fn rings_once_and_tells_next() {
        let store = Arc::new(Store::in_memory().unwrap());
        let alarms = Alarms::new(store);
        let items = vec![task("a", "2026-12-17T09:00:00Z", &[15, 0])];
        let q = QuietHours::default();
        // Первая проверка ничего прошлого не звонит.
        let (due, next) = alarms.scan(&items, &q, t("2026-12-17T08:40:00Z"));
        assert!(due.is_empty());
        assert_eq!(next, Some(t("2026-12-17T08:45:00Z")));
        let (due, next) = alarms.scan(&items, &q, t("2026-12-17T08:45:01Z"));
        assert_eq!(due.len(), 1);
        assert_eq!(due[0].fire.offset_min, 15);
        assert_eq!(next, Some(t("2026-12-17T09:00:00Z")));
        // Та же минута ещё раз — уже не звонит.
        let (due, _) = alarms.scan(&items, &q, t("2026-12-17T08:45:30Z"));
        assert!(due.is_empty());
        let (due, next) = alarms.scan(&items, &q, t("2026-12-17T09:00:02Z"));
        assert_eq!(due[0].fire.kind, FireKind::Deadline);
        assert_eq!(next, None);
    }

    #[test]
    fn sleep_through_deadline() {
        let items = vec![task("a", "2026-12-17T09:00:00Z", &[60, 15, 0])];
        let q = QuietHours::default();
        // Проснулся через 5 минут после срока: звенит один раз — сам срок.
        let (due, _) = plan(&items, &q, t("2026-12-17T07:00:00Z"), t("2026-12-17T09:05:00Z"));
        assert_eq!(due.len(), 1);
        assert_eq!(due[0].fire.kind, FireKind::Deadline);
        // Проснулся утром следующего дня: ничего не звенит.
        let (due, _) = plan(&items, &q, t("2026-12-17T07:00:00Z"), t("2026-12-18T07:00:00Z"));
        assert!(due.is_empty());
    }

    #[test]
    fn snooze_fire_and_closed_tasks() {
        let mut a = task("a", "2026-12-17T09:00:00Z", &[0]);
        a.snooze_at = Some(t("2026-12-17T09:10:00Z"));
        let mut b = task("b", "2026-12-17T09:05:00Z", &[0]);
        b.status = Status::Done;
        let (due, next) = plan(&[a, b], &QuietHours::default(), t("2026-12-17T09:01:00Z"), t("2026-12-17T09:10:00Z"));
        assert_eq!(due.len(), 1);
        assert_eq!(due[0].fire.kind, FireKind::Snooze);
        assert_eq!(next, None);
    }
}
