import AxeBuilder from "@axe-core/playwright";
import { expect, test } from "@playwright/test";

test("home page renders and has no serious accessibility violations", async ({ page }) => {
  await page.goto("/");
  await expect(page.getByRole("heading", { level: 1 })).toBeVisible();
  const results = await new AxeBuilder({ page }).withTags(["wcag2a", "wcag2aa", "wcag21aa"]).analyze();
  const serious = results.violations.filter((v) => v.impact === "serious" || v.impact === "critical");
  expect(serious, JSON.stringify(serious, null, 2)).toEqual([]);
});

test("skip link moves focus to main content", async ({ page, browserName }) => {
  await page.goto("/");
  // Safari / WebKit 默认 Tab 不经过链接（系统设置“按 Tab 键高亮显示每个项目”关闭时），按 Option+Tab（#766）
  await page.keyboard.press(browserName === "webkit" ? "Alt+Tab" : "Tab");
  await expect(page.getByRole("link", { name: "Skip to main content" })).toBeFocused();
});

test("checkout uses strict CSP and is not cached", async ({ request }) => {
  const res = await request.get("/checkout");
  const csp = res.headers()["content-security-policy"];
  expect(csp).toContain("script-src 'self' 'nonce-");
  expect(csp).toContain("https://js.stripe.com");
  expect(csp).not.toContain("unsafe-eval");
  expect(res.headers()["cache-control"]).toContain("no-store");
});

test("unknown pages return 404", async ({ request }) => {
  const res = await request.get("/definitely-not-here");
  expect(res.status()).toBe(404);
  // 不存在的类目：真实 HTTP 404（proxy 判定，不是流式输出后的软 404；UAT E9）
  const category = await request.get("/c/nothing-999");
  expect(category.status()).toBe(404);
  expect(await category.text()).toContain("Browse all categories");
});

test("login page is accessible and not cached", async ({ page, request }) => {
  await page.goto("/login");
  await expect(page.getByRole("heading", { name: "Sign in or create an account" })).toBeVisible();
  // 流式输出的内容换到位之前，页面上会短暂有两份表单：先等到只剩一份
  await expect(page.getByLabel("Email")).toHaveCount(1);
  await expect(page.getByLabel("Email")).toBeVisible();
  const results = await new AxeBuilder({ page }).withTags(["wcag2a", "wcag2aa", "wcag21aa"]).analyze();
  const serious = results.violations.filter((v) => v.impact === "serious" || v.impact === "critical");
  expect(serious, JSON.stringify(serious, null, 2)).toEqual([]);
  const res = await request.get("/login");
  expect(res.headers()["cache-control"]).toContain("no-store");
});

// 冒烟不启动后端：导购页面在接口不可用时仍返回结构完整的页面（只断言结构、robots 与缓存头，不断言数据）
test("search page renders, is not indexed and not cached", async ({ page, request }) => {
  await page.goto("/search?q=mug");
  await expect(page.getByRole("heading", { level: 1 })).toContainText("mug");
  await expect(page.locator('meta[name="robots"]')).toHaveAttribute("content", /noindex/);
  await expect(page.getByRole("search")).toBeVisible();
  const results = await new AxeBuilder({ page }).withTags(["wcag2a", "wcag2aa", "wcag21aa"]).analyze();
  const serious = results.violations.filter((v) => v.impact === "serious" || v.impact === "critical");
  expect(serious, JSON.stringify(serious, null, 2)).toEqual([]);
  const res = await request.get("/search?q=mug");
  expect(res.headers()["cache-control"]).toContain("no-store");
});

test("header search box submits to the search page", async ({ page }) => {
  await page.goto("/");
  await page.getByLabel("Search products").fill("kettle");
  await page.getByLabel("Search products").press("Enter");
  await expect(page).toHaveURL(/\/search\?q=kettle/);
  await expect(page.getByRole("heading", { level: 1 })).toContainText("kettle");
});

test("category pages render and are CDN-cacheable", async ({ page, request }) => {
  test.setTimeout(150_000);
  // 类目树在买家站缓存 60 秒：全新环境里类目由 global-setup 刚建，等缓存过期后才出现
  await expect(async () => {
    await page.goto("/c");
    await expect(page.getByRole("heading", { level: 1, name: "All categories" })).toBeVisible();
    await expect(page.locator('main a[href^="/c/"]').first()).toBeVisible({ timeout: 2_000 });
  }).toPass({ timeout: 120_000, intervals: [2_000, 5_000] });
  // 取页面上的第一个类目（桩是 /c/kitchen-1；对真实后端时类目 slug 随数据而变，写死会拿到 404，#766）
  const href = await page.locator('main a[href^="/c/"]').first().getAttribute("href");
  expect(href).toBeTruthy();
  const res = await request.get(href!);
  expect(res.status()).toBe(200);
  expect(res.headers()["cache-control"]).toContain("s-maxage=60");
});
