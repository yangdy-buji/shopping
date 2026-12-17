import { cleanup, render, screen } from "@testing-library/react";
import { createTranslator } from "next-intl";
import { afterEach, describe, expect, it, vi } from "vitest";
import zhCN from "../../../messages/zh-CN.json";
import { RehearsalBanner, rehearsalBuild } from "./rehearsal-banner";

afterEach(() => {
  cleanup();
  vi.unstubAllEnvs();
});

/** 生产彩排（scripts/deploy-prod.sh PROD_REHEARSAL=1）：买家站顶部“非正式环境”横幅。 */
describe("生产彩排横幅", () => {
  it("正式与 dev / staging 镜像（未设 NEXT_PUBLIC_SHOP_REHEARSAL）不显示", () => {
    expect(rehearsalBuild()).toBe(false);
    render(<RehearsalBanner />);
    expect(screen.queryByTestId("rehearsal-banner")).toBeNull();
  });

  it("彩排镜像显示，并说明不会真实扣款", () => {
    vi.stubEnv("NEXT_PUBLIC_SHOP_REHEARSAL", "1");
    expect(rehearsalBuild()).toBe(true);
    render(<RehearsalBanner />);
    const banner = screen.getByRole("alert");
    expect(banner.textContent).toContain("Not a live store");
    expect(banner.textContent).toContain("no real money");
  });

  it("中文文案", () => {
    const t = createTranslator({ locale: "zh-CN", messages: zhCN, namespace: "site.rehearsalBanner" });
    expect(t("notice")).toContain("非正式环境");
    expect(t("notice")).toContain("不会真实扣款");
  });
});
