import { describe, expect, it } from "vitest";
import { nextZoom, ZOOM_STEPS } from "./zoom";

describe("масштаб программы", () => {
  it("идёт по шагам и не выходит за края", () => {
    expect(nextZoom(100, 1)).toBe(110);
    expect(nextZoom(110, 1)).toBe(125);
    expect(nextZoom(125, -1)).toBe(110);
    expect(nextZoom(250, 1)).toBe(250);
    expect(nextZoom(80, -1)).toBe(80);
  });

  it("с промежуточного значения — к ближайшему шагу в нужную сторону", () => {
    expect(nextZoom(130, 1)).toBe(150);
    expect(nextZoom(130, -1)).toBe(125);
  });

  it("шаги совпадают с ядром", () => {
    expect(ZOOM_STEPS).toEqual([80, 90, 100, 110, 125, 150, 175, 200, 250]);
  });
});
