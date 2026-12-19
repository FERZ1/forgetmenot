//! Повторы: общие с сервером и телефоном примеры tools/recurrence/vectors.json.
//! Ответы в них посчитаны перебором по дням — независимо от этой реализации.

use fmn_core::repeat::{after_done, catch_up, Freq, Repeat};
use fmn_core::time::parse_iso;
use serde_json::Value;

fn vectors() -> Value {
    let path = std::path::Path::new(env!("CARGO_MANIFEST_DIR")).join("../../tools/recurrence/vectors.json");
    serde_json::from_str(&std::fs::read_to_string(path).expect("vectors.json")).expect("разбор vectors.json")
}

fn moment(v: &Value) -> Option<i64> {
    v.as_str().map(|s| parse_iso(s).expect("время в примере"))
}

fn rule(v: &Value) -> Repeat {
    Repeat {
        freq: Freq::from_wire(v["freq"].as_str().unwrap()).unwrap(),
        every: v["every"].as_u64().unwrap() as u32,
        days: v["days"].as_array().unwrap().iter().map(|d| d.as_u64().unwrap() as u32).collect(),
        anchor: moment(&v["anchor"]).unwrap(),
    }
}

fn reminders(v: &Value) -> Vec<i32> {
    v.as_array().unwrap().iter().map(|r| r.as_i64().unwrap() as i32).collect()
}

#[test]
fn next_after_matches_shared_examples() {
    for case in vectors()["next"].as_array().unwrap() {
        let got = rule(&case["rule"]).next_after(moment(&case["after"]).unwrap());
        assert_eq!(Some(got), moment(&case["expected"]), "{}", case["name"]);
    }
}

#[test]
fn catch_up_matches_shared_examples() {
    for case in vectors()["catch_up"].as_array().unwrap() {
        let got = catch_up(
            &rule(&case["rule"]),
            moment(&case["deadline"]).unwrap(),
            &reminders(&case["reminders"]),
            moment(&case["now"]).unwrap(),
        );
        assert_eq!(got, moment(&case["expected"]), "{}", case["name"]);
    }
}

#[test]
fn after_done_matches_shared_examples() {
    for case in vectors()["after_done"].as_array().unwrap() {
        let got = after_done(&rule(&case["rule"]), moment(&case["deadline"]).unwrap(), moment(&case["now"]).unwrap());
        assert_eq!(Some(got), moment(&case["expected"]), "{}", case["name"]);
    }
}
