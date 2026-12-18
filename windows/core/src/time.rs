//! Время. Внутри — миллисекунды UTC, как в базе телефона и на сервере;
//! часовой пояс всех сроков — Москва (решение из спецификации).

use chrono::{DateTime, NaiveDate, NaiveTime, SecondsFormat, TimeZone, Utc};
use chrono_tz::Tz;

pub const ZONE: Tz = chrono_tz::Europe::Moscow;

pub const MINUTE: i64 = 60_000;
pub const HOUR: i64 = 60 * MINUTE;
pub const DAY: i64 = 24 * HOUR;

pub fn now_ms() -> i64 {
    Utc::now().timestamp_millis()
}

pub fn utc(ms: i64) -> DateTime<Utc> {
    DateTime::from_timestamp_millis(ms).unwrap_or_default()
}

pub fn local(ms: i64) -> DateTime<Tz> {
    utc(ms).with_timezone(&ZONE)
}

pub fn local_date(ms: i64) -> NaiveDate {
    local(ms).date_naive()
}

pub fn local_time(ms: i64) -> NaiveTime {
    local(ms).time()
}

/// Момент по московской дате и времени.
pub fn at_local(date: NaiveDate, time: NaiveTime) -> i64 {
    match ZONE.from_local_datetime(&date.and_time(time)).earliest() {
        Some(moment) => moment.timestamp_millis(),
        // В Москве нет перевода часов; ветка — на случай, если правила когда-нибудь поменяют.
        None => date.and_time(time).and_utc().timestamp_millis(),
    }
}

/// Для сервера: «2026-12-17T10:15:30.123Z».
pub fn iso(ms: i64) -> String {
    utc(ms).to_rfc3339_opts(SecondsFormat::Millis, true)
}

/// От сервера приходит и «Z», и «+00:00», и микросекунды.
pub fn parse_iso(text: &str) -> Option<i64> {
    DateTime::parse_from_rfc3339(text).ok().map(|moment| moment.timestamp_millis())
}

/// «23:00» ↔ время суток. Сервер присылает «23:00:00».
pub fn parse_hhmm(text: &str) -> Option<NaiveTime> {
    NaiveTime::parse_from_str(text, "%H:%M:%S")
        .or_else(|_| NaiveTime::parse_from_str(text, "%H:%M"))
        .ok()
}

pub fn hhmm(time: NaiveTime) -> String {
    time.format("%H:%M").to_string()
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn iso_round_trip_keeps_milliseconds() {
        let ms = 1_797_502_530_123;
        assert_eq!(parse_iso(&iso(ms)), Some(ms));
        assert_eq!(iso(ms), "2026-12-17T10:15:30.123Z");
    }

    #[test]
    fn server_formats_are_accepted() {
        assert_eq!(parse_iso("2026-12-17T10:15:30.123000Z"), Some(1_797_502_530_123));
        assert_eq!(parse_iso("2026-12-17T13:15:30.123+03:00"), Some(1_797_502_530_123));
        assert_eq!(parse_iso("мусор"), None);
    }

    #[test]
    fn moscow_dates() {
        // 21:30 UTC — уже следующий день в Москве.
        let ms = parse_iso("2026-12-17T21:30:00Z").unwrap();
        assert_eq!(local_date(ms), NaiveDate::from_ymd_opt(2026, 12, 18).unwrap());
        assert_eq!(hhmm(local_time(ms)), "00:30");
        assert_eq!(at_local(local_date(ms), local_time(ms)), ms);
    }

    #[test]
    fn quiet_time_text() {
        assert_eq!(parse_hhmm("23:00:00"), NaiveTime::from_hms_opt(23, 0, 0));
        assert_eq!(parse_hhmm("07:15"), NaiveTime::from_hms_opt(7, 15, 0));
        assert_eq!(parse_hhmm("25:00"), None);
    }
}
