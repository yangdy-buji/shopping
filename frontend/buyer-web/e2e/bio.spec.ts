import AxeBuilder from "@axe-core/playwright";
import { expect, test } from "@playwright/test";
import { USING_MOCK_API } from "../playwright.config";

/** link-in-bio 页（平台 SPI G4）：条目链接是后端给的追踪短链；没有条目或后端不可用时为空状态。对桩运行（e2e/support/mock-api.mjs）。 */
test.describe("link-in-bio", () => {
  test.skip(!USING_MOCK_API, "数据来自桩；对真实后端由部署后核对");

  test("bio page lists tracked short links and is accessible", async ({ page }) => {
    await page.goto("/bio/vsmall");
    await expect(page.getByRole("heading", { level: 1, name: "VSmall" })).toBeVisible();
    await expect(page.getByRole("link", { name: "Bladeless Neck Fan" })).toHaveAttribute("href", "https://go.example.test/Ab3dE9");
    await expect(page.getByRole("link", { name: "Shop all fans" })).toHaveAttribute("href", "https://go.example.test/Zz9yX1");
    const results = await new AxeBuilder({ page }).withTags(["wcag2a", "wcag2aa", "wcag21aa"]).analyze();
    const serious = results.violations.filter((v) => v.impact === "serious" || v.impact === "critical");
    expect(serious, JSON.stringify(serious, null, 2)).toEqual([]);
  });

  test("bio page without entries shows an empty state", async ({ page }) => {
    await page.goto("/bio/nobody");
    await expect(page.getByRole("status")).toHaveText(/No links right now/);
    await page.goto("/bio");
    await expect(page.getByRole("link", { name: "Shop all fans" })).toBeVisible();
  });
});
