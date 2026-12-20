// Масштаб программы (0.5.1): шаги для Ctrl+колеса и Ctrl+плюс/минус — те же,
// что в ядре (core/src/settings.rs, ZOOM_STEPS).

export const ZOOM_STEPS = [80, 90, 100, 110, 125, 150, 175, 200, 250];

/** Соседний шаг масштаба: +1 — крупнее, −1 — мельче; дальше крайних — крайние. */
export function nextZoom(current: number, direction: 1 | -1): number {
  if (direction > 0) return ZOOM_STEPS.find((z) => z > current) ?? ZOOM_STEPS[ZOOM_STEPS.length - 1];
  return [...ZOOM_STEPS].reverse().find((z) => z < current) ?? ZOOM_STEPS[0];
}
