import { describe, expect, it } from "vitest";
import { wgs84ToGcj02 } from "./gcj02";

describe("wgs84ToGcj02", () => {
  it("与公开示例一致（天安门一带，误差 1 米内）", () => {
    const p = wgs84ToGcj02(116.404, 39.915);
    expect(Number(p.longitude)).toBeCloseTo(116.41024449916938, 5);
    expect(Number(p.latitude)).toBeCloseTo(39.91640428150164, 5);
  });
});
