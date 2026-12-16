import { render, screen } from "@testing-library/react";
import { describe, expect, it } from "vitest";
import { REHEARSAL, RehearsalBanner } from "./RehearsalBanner";

describe("生产彩排横幅", () => {
  it("正式与 dev / staging 构建（未设 VITE_SHOP_REHEARSAL）不显示", () => {
    expect(REHEARSAL).toBe(false);
    render(<RehearsalBanner />);
    expect(screen.queryByTestId("rehearsal-banner")).toBeNull();
  });

  it("彩排构建显示“非正式环境”且说明不会真实收款", () => {
    render(<RehearsalBanner enabled />);
    const banner = screen.getByTestId("rehearsal-banner");
    expect(banner.textContent).toContain("非正式环境");
    expect(banner.textContent).toContain("不会真实收款");
  });
});
