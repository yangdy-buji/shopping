import AxeBuilder from "@axe-core/playwright";
import { expect, test, type Page } from "@playwright/test";

/**
 * 无障碍（WCAG 2.1 AA；买家端前端架构 §6）：axe 检查首页、类目、搜索、详情、购物车、结算、订单与法律页面，
 * serious / critical 违规阻断（error）；moderate / minor 记为注解（warn，见报告）。
 * 冒烟模式（后端桩）下详情页用桩里的商品；对真实环境运行时详情页需 E2E_PRODUCT_PATH（如 /p/coolio-breeze-123），未设置时跳过。
 */
const MOCK = !process.env.E2E_BASE_URL && !process.env.E2E_BACKEND_URL;
const PRODUCT_PATH = MOCK ? "/p/coolio-breeze-9007199254740993" : process.env.E2E_PRODUCT_PATH;

async function axe(page: Page, label: string) {
  const results = await new AxeBuilder({ page }).withTags(["wcag2a", "wcag2aa", "wcag21a", "wcag21aa"]).analyze();
  const blocking = results.violations.filter((v) => v.impact === "serious" || v.impact === "critical");
  const minor = results.violations.filter((v) => !blocking.includes(v));
  if (minor.length > 0) {
    test.info().annotations.push({
      type: "axe-warn",
      description: `${label}: ${minor.map((v) => `${v.id}(${v.nodes.length})`).join(", ")}`,
    });
  }
  const detail = blocking.map((v) => ({ id: v.id, impact: v.impact, nodes: v.nodes.map((n) => n.target) }));
  expect(blocking, `${label}\n${JSON.stringify(detail, null, 2)}`).toEqual([]);
}

const PAGES: { label: string; path: string | undefined }[] = [
  { label: "首页", path: "/" },
  { label: "类目总览", path: "/c" },
  { label: "类目列表", path: "/c/kitchen-1" },
  { label: "搜索", path: "/search?q=fan" },
  { label: "商品详情", path: PRODUCT_PATH },
  { label: "购物车", path: "/cart" },
  { label: "结算", path: "/checkout" },
  { label: "订单", path: "/orders" },
  { label: "登录", path: "/login" },
];

for (const p of PAGES) {
  test(`axe：${p.label}`, async ({ page }) => {
    test.skip(!p.path, "需要 E2E_PRODUCT_PATH");
    await page.goto(p.path!);
    await page.waitForLoadState("networkidle");
    // 首访横幅也在检查范围内；关闭横幅后再查一次页面主体
    await axe(page, `${p.label}（含同意横幅）`);
    const reject = page.getByRole("button", { name: "Reject non-essential" });
    if (await reject.isVisible()) {
      await reject.click();
      await axe(page, p.label);
    }
  });
}

test("axe：同意偏好中心（模态框，焦点进入第一个可操作控件）", async ({ page }) => {
  await page.goto("/");
  await page.getByRole("button", { name: "Manage preferences" }).click();
  await expect(page.getByRole("dialog", { name: "Cookie preferences" })).toBeVisible();
  await expect(page.getByLabel("Analytics")).toBeFocused();
  await axe(page, "偏好中心");
});

test("axe：法律与政策页面", async ({ page }) => {
  test.skip(!MOCK, "真实环境开关默认关闭");
  const paths = [
    "/policies/privacy",
    "/policies/notice-at-collection",
    "/policies/returns",
    "/policies/shipping",
    "/policies/terms",
    "/policies/accessibility",
    "/privacy-choices",
    "/contact",
  ];
  for (const path of paths) {
    await page.goto(path);
    await page.waitForLoadState("networkidle");
    await axe(page, path);
  }
});

test("详情页首图优先加载（LCP）且有替代文本", async ({ page }) => {
  test.skip(!PRODUCT_PATH, "需要 E2E_PRODUCT_PATH");
  await page.goto(PRODUCT_PATH!);
  const hero = page.locator("main img").first();
  await expect(hero).toHaveAttribute("alt", /.+/);
  expect(await hero.getAttribute("fetchpriority")).toBe("high");
});
