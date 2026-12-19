// Перетаскивание мышью — на событиях указателя, без HTML5 drag-and-drop.
//
// На Windows HTML5-перетаскивание внутри окна не работает вовсе: Tauri
// подменяет обработчик перетаскивания WebView2 своим, чтобы принимать файлы из
// Проводника (вложения), и события dragover/drop до страницы не доходят. Под
// Linux, где идёт живая проверка, оно работало бы — тем коварнее. Поэтому
// порядок чек-листа и категорий и перенос срока в календаре — здесь.
//
// Цель броска — ближайший к курсору элемент с атрибутом data-drop; пока над
// ним курсор, у него есть атрибут data-drop-over (подсветка — в styles.css).

import type React from "react";

const THRESHOLD = 5;

export interface DragOptions<T> {
  payload: T;
  /** Подпись «призрака», который едет за курсором. */
  label: string;
  onDrop: (payload: T, target: HTMLElement) => void;
}

function swallowClick(e: Event) {
  e.stopPropagation();
  e.preventDefault();
}

/** Начать перетаскивание из onPointerDown. Щелчки по кнопкам и полям строки — не перетаскивание. */
export function startDrag<T>(e: React.PointerEvent, options: DragOptions<T>): void {
  if (e.button !== 0) return;
  const origin = e.target as HTMLElement;
  if (origin.closest("input, textarea, button, a, select, [data-no-drag]")) return;
  const x0 = e.clientX;
  const y0 = e.clientY;
  let ghost: HTMLElement | null = null;
  let over: HTMLElement | null = null;

  const setOver = (el: HTMLElement | null) => {
    if (over === el) return;
    over?.removeAttribute("data-drop-over");
    over = el;
    over?.setAttribute("data-drop-over", "");
  };

  const move = (ev: PointerEvent) => {
    if (!ghost) {
      if (Math.hypot(ev.clientX - x0, ev.clientY - y0) < THRESHOLD) return;
      ghost = document.createElement("div");
      ghost.className = "drag-ghost";
      ghost.textContent = options.label;
      document.body.appendChild(ghost);
      document.body.classList.add("dragging");
      window.getSelection()?.removeAllRanges();
    }
    ev.preventDefault();
    ghost.style.transform = `translate(${ev.clientX + 14}px, ${ev.clientY + 10}px)`;
    const under = document.elementFromPoint(ev.clientX, ev.clientY) as HTMLElement | null;
    setOver(under?.closest<HTMLElement>("[data-drop]") ?? null);
  };

  const finish = (drop: boolean) => {
    window.removeEventListener("pointermove", move);
    window.removeEventListener("pointerup", up);
    window.removeEventListener("pointercancel", cancel);
    window.removeEventListener("keydown", key, true);
    window.removeEventListener("blur", cancel);
    const target = over;
    setOver(null);
    if (!ghost) return;
    ghost.remove();
    document.body.classList.remove("dragging");
    // Браузер пришлёт щелчок после отпускания — это не щелчок, а конец перетаскивания.
    window.addEventListener("click", swallowClick, { capture: true, once: true });
    setTimeout(() => window.removeEventListener("click", swallowClick, { capture: true }), 0);
    if (drop && target) options.onDrop(options.payload, target);
  };
  const up = () => finish(true);
  const cancel = () => finish(false);
  const key = (ev: KeyboardEvent) => {
    if (ev.key === "Escape") {
      ev.preventDefault();
      ev.stopPropagation();
      finish(false);
    }
  };

  window.addEventListener("pointermove", move);
  window.addEventListener("pointerup", up);
  window.addEventListener("pointercancel", cancel);
  window.addEventListener("keydown", key, true);
  window.addEventListener("blur", cancel);
}

/** Номер цели броска из её data-drop. */
export function dropIndex(target: HTMLElement): number {
  return Number(target.dataset.drop);
}
