//! Расписание напоминаний — повтор server/fmn/reminders.py и телефона
//! (android/.../domain/Reminders.kt).
//!
//! Правила из спецификации: эскалация по умолчанию за 60, 15 и 0 минут;
//! набор смещений свой у каждой задачи; после срока напоминания прекращаются;
//! в тихие часы напоминание приходит без звука, кроме критичного приоритета.

use chrono::NaiveTime;
use serde::{Deserialize, Serialize};

use crate::model::{Alert, Item, Priority};
use crate::time::{self, MINUTE};

pub const DEFAULT_OFFSETS: [i32; 3] = [60, 15, 0];
pub const SNOOZE_CHOICES: [i32; 3] = [10, 30, 60];
/// Варианты в редакторе: день, 3 часа, час, 30 минут, 15 минут, 5 минут, в срок.
pub const EDITOR_CHOICES: [i32; 7] = [24 * 60, 3 * 60, 60, 30, 15, 5, 0];
pub const MAX_OFFSET: i32 = 60 * 24 * 30;
pub const MAX_COUNT: usize = 10;

/// Тихие часы: окно может переходить через полночь (23:00–08:00 — обычный случай).
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub struct QuietHours {
    pub enabled: bool,
    pub from: NaiveTime,
    pub to: NaiveTime,
}

impl Default for QuietHours {
    /// Те же значения, что по умолчанию у пользователя на сервере.
    fn default() -> Self {
        QuietHours {
            enabled: true,
            from: NaiveTime::from_hms_opt(23, 0, 0).expect("23:00"),
            to: NaiveTime::from_hms_opt(8, 0, 0).expect("08:00"),
        }
    }
}

impl QuietHours {
    pub fn contains(&self, moment: NaiveTime) -> bool {
        if !self.enabled || self.from == self.to {
            return false;
        }
        if self.from < self.to {
            moment >= self.from && moment < self.to
        } else {
            moment >= self.from || moment < self.to
        }
    }
}

/// Для экрана и файла настроек — «23:00».
#[derive(Clone, Debug, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct QuietHoursDto {
    pub enabled: bool,
    pub from: String,
    pub to: String,
}

impl From<QuietHours> for QuietHoursDto {
    fn from(q: QuietHours) -> Self {
        QuietHoursDto { enabled: q.enabled, from: time::hhmm(q.from), to: time::hhmm(q.to) }
    }
}

impl QuietHoursDto {
    pub fn parse(&self) -> Option<QuietHours> {
        Some(QuietHours { enabled: self.enabled, from: time::parse_hhmm(&self.from)?, to: time::parse_hhmm(&self.to)? })
    }
}

#[derive(Clone, Copy, Debug, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "lowercase")]
pub enum FireKind {
    /// Предупреждение заранее: за 60, за 15 минут и т. п.
    Reminder,
    /// Наступил срок.
    Deadline,
    /// Повтор после «отложить 10/30/60 минут».
    Snooze,
}

/// Одно срабатывание: когда, за сколько минут до срока, какого рода и со звуком ли.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub struct Fire {
    pub at: i64,
    pub offset_min: i32,
    pub kind: FireKind,
    pub silent: bool,
}

/// Те же правила, что у сервера: 0..30 дней, без повторов, от большего к меньшему, не больше десяти.
pub fn clean(offsets: &[i32]) -> Vec<i32> {
    let mut out: Vec<i32> = offsets.iter().copied().filter(|o| (0..=MAX_OFFSET).contains(o)).collect();
    out.sort_unstable_by(|a, b| b.cmp(a));
    out.dedup();
    out.truncate(MAX_COUNT);
    out
}

pub fn is_silent(at: i64, priority: Priority, quiet: &QuietHours) -> bool {
    priority != Priority::Critical && quiet.contains(time::local_time(at))
}

/// Будущие (строго после `now`) срабатывания по сроку.
pub fn schedule(deadline_at: Option<i64>, offsets: &[i32], now: i64, priority: Priority, quiet: &QuietHours) -> Vec<Fire> {
    let Some(deadline) = deadline_at else { return Vec::new() };
    let mut fires: Vec<Fire> = clean(offsets)
        .into_iter()
        .filter_map(|offset| {
            let at = deadline - i64::from(offset) * MINUTE;
            (at > now).then(|| Fire {
                at,
                offset_min: offset,
                kind: if offset == 0 { FireKind::Deadline } else { FireKind::Reminder },
                silent: is_silent(at, priority, quiet),
            })
        })
        .collect();
    fires.sort_by_key(|f| f.at);
    fires
}

/// Все срабатывания задачи строго после `after`: точки эскалации и повтор
/// после «отложить». Закрытая, удалённая задача и заметка не звонят.
///
/// Повтор звонит со звуком и в тихие часы: его только что попросил человек.
pub fn upcoming(item: &Item, after: i64, quiet: &QuietHours) -> Vec<Fire> {
    if !item.is_open() {
        return Vec::new();
    }
    let mut fires = schedule(item.deadline_at, &item.reminders, after, item.priority, quiet);
    if let Some(snooze) = item.snooze_at {
        if snooze > after {
            fires.push(Fire { at: snooze, offset_min: 0, kind: FireKind::Snooze, silent: false });
        }
    }
    // «Напоминать уведомлением» (этап 6): окно звонка появляется, но без звука.
    if item.content.alert == Alert::Quiet {
        for fire in &mut fires {
            fire.silent = true;
        }
    }
    fires.sort_by_key(|f| f.at);
    fires
}

pub fn snooze_until(now: i64, minutes: i32) -> i64 {
    let minutes = if SNOOZE_CHOICES.contains(&minutes) { minutes } else { SNOOZE_CHOICES[0] };
    now + i64::from(minutes) * MINUTE
}

/// Попадает ли хоть одно будущее срабатывание в тихие часы — подсказка в редакторе.
pub fn any_silent(deadline_at: Option<i64>, offsets: &[i32], now: i64, priority: Priority, quiet: &QuietHours) -> bool {
    schedule(deadline_at, offsets, now, priority, quiet).iter().any(|f| f.silent)
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::model::Status;
    use crate::time::parse_iso;

    fn t(text: &str) -> i64 {
        parse_iso(text).unwrap()
    }

    fn task(deadline: &str, reminders: &[i32]) -> Item {
        Item {
            id: "x".into(),
            title: "t".into(),
            body: String::new(),
            deadline_at: Some(t(deadline)),
            status: Status::Planned,
            priority: Priority::Normal,
            reminders: reminders.to_vec(),
            created_at: t("2026-12-17T06:00:00Z"),
            updated_at: t("2026-12-17T06:00:00Z"),
            completed_at: None,
            deleted_at: None,
            snooze_at: None,
            content: Default::default(),
        }
    }

    #[test]
    fn clean_matches_server_rules() {
        assert_eq!(clean(&[0, 15, 60, 15, -5, 60 * 24 * 31]), vec![60, 15, 0]);
        assert_eq!(clean(&(0..20).collect::<Vec<_>>()).len(), MAX_COUNT);
    }

    #[test]
    fn quiet_hours_across_midnight() {
        let q = QuietHours::default();
        let at = |h, m| NaiveTime::from_hms_opt(h, m, 0).unwrap();
        assert!(q.contains(at(23, 0)));
        assert!(q.contains(at(3, 0)));
        assert!(!q.contains(at(8, 0)));
        assert!(!q.contains(at(22, 59)));
        assert!(!QuietHours { enabled: false, ..q }.contains(at(3, 0)));
        let day = QuietHours { enabled: true, from: at(13, 0), to: at(14, 0) };
        assert!(day.contains(at(13, 30)) && !day.contains(at(14, 0)));
    }

    #[test]
    fn escalation_in_order_and_only_future() {
        // Срок 12:00 по Москве = 09:00 UTC.
        let item = task("2026-12-17T09:00:00Z", &[60, 15, 0]);
        let fires = upcoming(&item, t("2026-12-17T08:10:00Z"), &QuietHours::default());
        assert_eq!(fires.iter().map(|f| f.offset_min).collect::<Vec<_>>(), vec![15, 0]);
        assert_eq!(fires[1].kind, FireKind::Deadline);
        assert!(fires.iter().all(|f| !f.silent));
    }

    #[test]
    fn quiet_hours_silence_except_critical() {
        // Срок 23:30 по Москве = 20:30 UTC: «в срок» попадает в тихие часы.
        let mut item = task("2026-12-17T20:30:00Z", &[60, 0]);
        let fires = upcoming(&item, t("2026-12-17T12:00:00Z"), &QuietHours::default());
        assert_eq!(fires.iter().map(|f| f.silent).collect::<Vec<_>>(), vec![false, true]);
        item.priority = Priority::Critical;
        assert!(upcoming(&item, t("2026-12-17T12:00:00Z"), &QuietHours::default()).iter().all(|f| !f.silent));
    }

    #[test]
    fn quiet_alert_shows_without_sound() {
        let mut item = task("2026-12-17T15:00:00Z", &[60, 15, 0]);
        item.priority = Priority::Critical;
        item.content.alert = crate::model::Alert::Quiet;
        item.snooze_at = Some(t("2026-12-17T14:30:00Z"));
        let fires = upcoming(&item, t("2026-12-17T12:00:00Z"), &QuietHours::default());
        assert!(!fires.is_empty() && fires.iter().all(|f| f.silent), "уведомлением — значит без звука");
    }

    #[test]
    fn snooze_rings_even_in_quiet_hours_and_closed_items_never() {
        let mut item = task("2026-12-17T20:30:00Z", &[]);
        item.snooze_at = Some(t("2026-12-17T21:00:00Z"));
        let fires = upcoming(&item, t("2026-12-17T20:31:00Z"), &QuietHours::default());
        assert_eq!(fires.len(), 1);
        assert_eq!(fires[0].kind, FireKind::Snooze);
        assert!(!fires[0].silent);
        item.status = Status::Done;
        assert!(upcoming(&item, t("2026-12-17T20:31:00Z"), &QuietHours::default()).is_empty());
        let note = Item { deadline_at: None, ..task("2026-12-17T20:30:00Z", &[60]) };
        assert!(upcoming(&note, 0, &QuietHours::default()).is_empty());
    }

    #[test]
    fn snooze_choices() {
        let now = t("2026-12-17T10:00:00Z");
        assert_eq!(snooze_until(now, 30), now + 30 * MINUTE);
        assert_eq!(snooze_until(now, 7), now + 10 * MINUTE);
    }
}
