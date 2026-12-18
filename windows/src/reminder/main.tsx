// Окно звонка: карточки сработавших напоминаний в углу экрана, поверх всех
// окон. Окно не забирает фокус. Карточка уходит, когда на неё ответили здесь
// или на другом устройстве; звук отзвенел — карточка остаётся.

import { StrictMode, useEffect, useLayoutEffect, useRef, useState } from "react";
import { createRoot } from "react-dom/client";
import { call, on } from "../lib/backend";
import { byRemaining, SNOOZE_CHOICES, type Urgency } from "../lib/domain";
import * as F from "../lib/format";
import { setLanguage, t } from "../lib/i18n";
import type { Language, Ring } from "../lib/types";
import "../styles.css";

interface RingsView {
  rings: Ring[];
  language: Language;
}

const urgencyColor: Record<Urgency, string> = {
  none: "var(--accent)",
  calm: "var(--calm)",
  soon: "var(--soon)",
  pressing: "var(--pressing)",
  burning: "var(--burning)",
  overdue: "var(--overdue)",
};

/** Цвет полосы — как у строки списка: по тому, сколько осталось до срока. */
function color(ring: Ring): string {
  if (ring.test) return "var(--accent)";
  if (ring.kind !== "reminder" || ring.deadlineAt === null) return "var(--burning)";
  return urgencyColor[byRemaining(ring.deadlineAt, ring.firedAt)];
}

/** «за 1 ч до срока · срок 14:00», «Наступил срок», «Повтор · срок 14:00» — как на телефоне. */
function subtitle(ring: Ring): string {
  const head =
    ring.kind === "reminder" ? t("ring_before", F.offsetLabel(ring.offsetMin)) : ring.kind === "deadline" ? t("ring_deadline_now") : t("ring_snoozed");
  if (ring.deadlineAt === null || ring.test) return head;
  return t("ring_line", head, F.deadline(ring.deadlineAt, Date.now()));
}

function Card({ ring }: { ring: Ring }) {
  const send = (cmd: string, args: Record<string, unknown> = {}) => call(cmd, { id: ring.id, ...args });
  return (
    <div className={ring.sounding ? "ring sounding" : "ring"} style={{ ["--ring-color" as string]: color(ring) }}>
      <div className="head">
        <span className="grow">{subtitle(ring)}</span>
        {!ring.test && (
          <button className="text" onClick={() => send("ring_open")}>
            {t("action_open")}
          </button>
        )}
        <button title={t("ring_dismiss")} aria-label={t("ring_dismiss")} onClick={() => send("ring_dismiss")}>
          ✕
        </button>
      </div>
      {ring.test ? (
        <div className="what">{t("test_ring_title")}</div>
      ) : (
        <div className="what opens" role="button" tabIndex={0} onClick={() => send("ring_open")}>
          {ring.title}
        </div>
      )}
      <div className="acts">
        <button className="main" onClick={() => send("ring_done")}>
          {t("action_done")}
        </button>
        {!ring.test &&
          SNOOZE_CHOICES.map((m) => (
            <button key={m} onClick={() => send("ring_snooze", { minutes: m })}>
              {t("snooze_minutes", m)}
            </button>
          ))}
      </div>
      {ring.silent && <div className="quiet">{t("ring_silent")}</div>}
    </div>
  );
}

function Reminder() {
  const [rings, setRings] = useState<Ring[]>([]);
  const [, setLangTick] = useState(0);
  const box = useRef<HTMLDivElement>(null);

  useEffect(() => {
    const apply = (view: RingsView) => {
      setLanguage(view.language);
      setLangTick((n) => n + 1);
      setRings(view.rings);
    };
    call<RingsView>("rings").then(apply);
    const off = on<RingsView>("rings", apply);
    return () => {
      off.then((f) => f());
    };
  }, []);

  // Окно подстраивает высоту под карточки.
  useLayoutEffect(() => {
    const el = box.current;
    if (!el) return;
    let last = 0;
    const fit = () => {
      const height = Math.ceil(el.getBoundingClientRect().height);
      if (height > 0 && height !== last) {
        last = height;
        call("reminder_fit", { height });
      }
    };
    fit();
    const observer = new ResizeObserver(fit);
    observer.observe(el);
    return () => observer.disconnect();
  }, []);

  return (
    <div className="reminder" ref={box}>
      {rings.map((r) => (
        <Card ring={r} key={r.id} />
      ))}
    </div>
  );
}

document.documentElement.dataset.theme = "dark";
createRoot(document.getElementById("root")!).render(
  <StrictMode>
    <Reminder />
  </StrictMode>,
);
