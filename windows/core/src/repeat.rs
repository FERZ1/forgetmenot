//! Повторы по расписанию (этап 5) — тот же алгоритм, что на сервере
//! (server/fmn/recurrence.py) и на телефоне (domain/Repeat.kt). Все три
//! сверяются по общим примерам tools/recurrence/vectors.json.
//!
//! Повторяющаяся задача — одна запись. Её срок — ближайший раз. «Готово»
//! переносит срок на следующий раз, а невыполненный раз сменяется следующим
//! сам, незадолго до первого напоминания следующего. В историю ложится
//! «сделано» или «пропущено», чек-лист сбрасывается.
//!
//! От якоря (`anchor`) берутся время суток, число месяца, месяц года и
//! чётность недель при шаге больше одного. Перенос одного раза — перетащили в
//! календаре, отложили на день — якорь не трогает. Даты — по Москве; 31-е в
//! коротком месяце — последний день, 29 февраля в невисокосный год — 28-е.

use chrono::{Datelike, NaiveDate, TimeDelta};
use serde::{Deserialize, Serialize};

use crate::time::{self, MINUTE};

pub const MAX_EVERY: u32 = 99;
/// Сколько последних разов помнит запись.
pub const MAX_HISTORY: usize = 30;
/// Пропущенный раз сменяется следующим за столько до первого напоминания следующего.
pub const ADVANCE_MARGIN: i64 = 5 * MINUTE;

#[derive(Clone, Copy, Debug, PartialEq, Eq, Hash, Serialize, Deserialize)]
#[serde(rename_all = "lowercase")]
pub enum Freq {
    Day,
    Week,
    Month,
    Year,
}

impl Freq {
    pub fn wire(self) -> &'static str {
        match self {
            Freq::Day => "day",
            Freq::Week => "week",
            Freq::Month => "month",
            Freq::Year => "year",
        }
    }

    pub fn from_wire(value: &str) -> Option<Freq> {
        match value {
            "day" => Some(Freq::Day),
            "week" => Some(Freq::Week),
            "month" => Some(Freq::Month),
            "year" => Some(Freq::Year),
            _ => None,
        }
    }
}

/// Правило повтора. `days` — дни недели для `Week`: 1 — понедельник … 7 — воскресенье.
#[derive(Clone, Debug, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct Repeat {
    pub freq: Freq,
    pub every: u32,
    #[serde(default)]
    pub days: Vec<u32>,
    pub anchor: i64,
}

/// Один раз повторяющейся задачи: `at` — его срок, `when` — когда отметили.
#[derive(Clone, Copy, Debug, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct HistoryEntry {
    pub at: i64,
    pub done: bool,
    pub when: i64,
}

fn monday(day: NaiveDate) -> NaiveDate {
    day - TimeDelta::days(i64::from(day.weekday().num_days_from_monday()))
}

/// Число месяца, срезанное до последнего дня: 31 апреля — это 30-е.
fn clamped(year: i32, month: u32, day: u32) -> Option<NaiveDate> {
    (28..=day.max(28)).rev().find_map(|d| NaiveDate::from_ymd_opt(year, month, d.min(day)))
}

impl Repeat {
    /// Правило в одном виде с сервером: шаг 1–99, дни недели по порядку без
    /// повторов, у недели без дней — день недели якоря, у остальных — без дней.
    pub fn cleaned(&self) -> Repeat {
        let every = self.every.clamp(1, MAX_EVERY);
        let mut days: Vec<u32> = if self.freq == Freq::Week {
            self.days.iter().copied().filter(|d| (1..=7).contains(d)).collect()
        } else {
            Vec::new()
        };
        days.sort_unstable();
        days.dedup();
        if self.freq == Freq::Week && days.is_empty() {
            days.push(time::local_date(self.anchor).weekday().number_from_monday());
        }
        Repeat { freq: self.freq, every, days, anchor: self.anchor }
    }

    /// Дни-кандидаты i-го шага от недели, месяца или года, где лежит `after`.
    fn candidates(&self, start: NaiveDate, after_day: NaiveDate, i: i64) -> Vec<NaiveDate> {
        let every = i64::from(self.every);
        match self.freq {
            Freq::Day => {
                let k = (after_day - start).num_days().div_euclid(every).max(0);
                vec![start + TimeDelta::days((k + i) * every)]
            }
            Freq::Week => {
                let first = monday(start);
                let mut w = ((monday(after_day) - first).num_days() / 7).max(0);
                w -= w % every;
                let week = first + TimeDelta::weeks(w + i * every);
                self.days
                    .iter()
                    .map(|d| week + TimeDelta::days(i64::from(*d) - 1))
                    .filter(|d| *d >= start)
                    .collect()
            }
            Freq::Month => {
                let months = (i64::from(after_day.year() - start.year()) * 12 + i64::from(after_day.month())
                    - i64::from(start.month()))
                .max(0);
                let total = i64::from(start.month0()) + months - months % every + i * every;
                let year = i64::from(start.year()) + total.div_euclid(12);
                clamped(year as i32, total.rem_euclid(12) as u32 + 1, start.day()).into_iter().collect()
            }
            Freq::Year => {
                let years = i64::from(after_day.year() - start.year()).max(0);
                let year = i64::from(start.year()) + years - years % every + i * every;
                clamped(year as i32, start.month(), start.day()).into_iter().collect()
            }
        }
    }

    /// Первый раз по расписанию строго позже `after`.
    pub fn next_after(&self, after: i64) -> i64 {
        let rule = self.cleaned();
        let start = time::local(rule.anchor);
        let (day, clock) = (start.date_naive(), start.time());
        let after_day = time::local_date(after);
        // По расчёту хватает двух шагов; запас — на всякий случай, без бесконечного цикла.
        for i in 0..1000 {
            for candidate in rule.candidates(day, after_day, i) {
                let moment = time::at_local(candidate, clock);
                if moment > after {
                    return moment;
                }
            }
        }
        after + time::DAY
    }

    /// Разы строго после `after` и не позже `until` — для календаря.
    pub fn occurrences(&self, after: i64, until: i64, limit: usize) -> Vec<i64> {
        let mut out = Vec::new();
        let mut moment = after;
        while out.len() < limit {
            moment = self.next_after(moment);
            if moment > until {
                break;
            }
            out.push(moment);
        }
        out
    }
}

/// Самое раннее напоминание — за сколько до срока.
pub fn lead(reminders: &[i32]) -> i64 {
    i64::from(reminders.iter().copied().max().unwrap_or(0).max(0)) * MINUTE
}

/// Когда невыполненный раз сменяется следующим: перед первым напоминанием
/// следующего раза, но не раньше собственного срока.
pub fn advance_at(rule: &Repeat, deadline: i64, reminders: &[i32]) -> i64 {
    deadline.max(rule.next_after(deadline) - lead(reminders) - ADVANCE_MARGIN)
}

/// Новый срок, если текущий раз пора считать пропущенным. Молчавшее долго
/// устройство встаёт сразу на тот раз, чьё окно уже открылось.
pub fn catch_up(rule: &Repeat, deadline: i64, reminders: &[i32], now: i64) -> Option<i64> {
    if now < advance_at(rule, deadline, reminders) {
        return None;
    }
    let mut moment = rule.next_after(deadline);
    for _ in 0..100_000 {
        if now < advance_at(rule, moment, reminders) {
            break;
        }
        moment = rule.next_after(moment);
    }
    Some(moment)
}

/// Новый срок после «Готово»: следующий раз после срока и после «сейчас».
pub fn after_done(rule: &Repeat, deadline: i64, now: i64) -> i64 {
    rule.next_after(deadline.max(now))
}

/// История по времени разов: один раз — одна запись (сделано сильнее пропуска,
/// при равенстве — раньше отмеченный), не больше [`MAX_HISTORY`] последних.
pub fn clean_history(entries: &[HistoryEntry]) -> Vec<HistoryEntry> {
    let mut by_at: std::collections::BTreeMap<i64, HistoryEntry> = std::collections::BTreeMap::new();
    for entry in entries {
        by_at
            .entry(entry.at)
            .and_modify(|known| *known = stronger(*known, *entry))
            .or_insert(*entry);
    }
    let all: Vec<HistoryEntry> = by_at.into_values().collect();
    all[all.len().saturating_sub(MAX_HISTORY)..].to_vec()
}

fn stronger(a: HistoryEntry, b: HistoryEntry) -> HistoryEntry {
    if a.done != b.done {
        if a.done {
            a
        } else {
            b
        }
    } else if a.when <= b.when {
        a
    } else {
        b
    }
}

/// Объединить две истории (свою и сервера) — для перехода со старой версии.
pub fn union_history(a: &[HistoryEntry], b: &[HistoryEntry]) -> Vec<HistoryEntry> {
    clean_history(&[a, b].concat())
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::time::parse_iso;

    fn t(s: &str) -> i64 {
        parse_iso(s).unwrap()
    }

    #[test]
    fn week_without_days_takes_anchor_weekday() {
        let rule = Repeat { freq: Freq::Week, every: 1, days: vec![], anchor: t("2026-12-24T15:30:00Z") };
        assert_eq!(rule.cleaned().days, vec![4]);
        let day = Repeat { freq: Freq::Day, every: 0, days: vec![1, 9], anchor: 0 };
        assert_eq!(day.cleaned(), Repeat { freq: Freq::Day, every: 1, days: vec![], anchor: 0 });
    }

    #[test]
    fn history_keeps_one_entry_per_occurrence_and_the_latest_thirty() {
        let d = t("2026-12-21T06:00:00Z");
        let merged = union_history(
            &[HistoryEntry { at: d, done: false, when: d + 100 }],
            &[HistoryEntry { at: d, done: true, when: d + 200 }],
        );
        assert_eq!(merged, vec![HistoryEntry { at: d, done: true, when: d + 200 }]);
        let many: Vec<HistoryEntry> =
            (0..40).map(|i| HistoryEntry { at: d + i * time::DAY, done: true, when: d }).collect();
        let cut = clean_history(&many);
        assert_eq!(cut.len(), MAX_HISTORY);
        assert_eq!(cut[0].at, d + 10 * time::DAY);
    }

    #[test]
    fn calendar_occurrences_follow_one_another() {
        let rule = Repeat { freq: Freq::Week, every: 1, days: vec![1, 3], anchor: t("2026-12-21T06:00:00Z") };
        let got = rule.occurrences(t("2026-12-21T06:00:00Z"), t("2027-01-04T06:00:00Z"), 100);
        assert_eq!(
            got,
            vec![t("2026-12-23T06:00:00Z"), t("2026-12-28T06:00:00Z"), t("2026-12-30T06:00:00Z"), t("2027-01-04T06:00:00Z")]
        );
    }
}
