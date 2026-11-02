import { expect, test, type Page, type Request } from "@playwright/test";

/**
 * 隐私合规（迭代 4 切片 4；用户决定 #3、#5）：同意前不加载统计脚本、GPC 识别、同意 Cookie 可撤回、法律页面开关、结算页不加载 gtag。
 * PR 冒烟（后端桩：法律页面开关打开、GA4 衡量 ID = G-E2ETEST01）全部真跑；对真实环境（E2E_BASE_URL）运行时开关默认关闭，
 * 只断言“页面 404、页脚不链接、不加载 gtag”。
 */
const MOCK = !process.env.E2E_BASE_URL && !process.env.E2E_BACKEND_URL;
const GTAG = /googletagmanager\.com\/gtag\/js/;

/** 拦截 gtag（不访问外网），记录请求。 */
async function stubGtag(page: Page): Promise<Request[]> {
  const hits: Request[] = [];
  await page.route(GTAG, async (route) => {
    hits.push(route.request());
    await route.fulfill({ status: 200, contentType: "application/javascript", body: "/* gtag stub */" });
  });
  await page.route(/google-analytics\.com|analytics\.google\.com/, (route) => route.fulfill({ status: 204, body: "" }));
  return hits;
}

const banner = (page: Page) => page.getByRole("region", { name: "Cookie consent" });

test.describe("同意层与 GA4", () => {
  test("同意前不加载任何统计脚本；接受分析后才加载 gtag，dataLayer 只含 id、金额、数量、类目", async ({ page }) => {
    const hits = await stubGtag(page);
    await page.goto("/search?q=fan");
    await expect(banner(page)).toBeVisible();
    await page.waitForLoadState("networkidle");
    expect(hits).toHaveLength(0);
    expect(await page.evaluate(() => typeof (window as { gtag?: unknown }).gtag)).toBe("undefined");

    await page.getByRole("button", { name: "Accept all" }).click();
    await expect(banner(page)).toBeHidden();
    const cookie = (await page.context().cookies()).find((c) => c.name === "yy_consent");
    expect(cookie?.sameSite).toBe("Lax");
    expect(cookie?.httpOnly).toBe(false);
    expect(decodeURIComponent(cookie?.value ?? "")).toMatch(/a=1/);

    if (!MOCK) return; // 真实环境默认未配置衡量 ID
    await expect.poll(() => hits.length).toBeGreaterThan(0);
    expect(hits[0].url()).toContain("id=G-E2ETEST01");
    const events = await page.evaluate(() =>
      ((window as { dataLayer?: unknown[] }).dataLayer ?? []).filter((e) => (e as { event?: string })?.event === "view_item_list"),
    );
    expect(events.length).toBeGreaterThan(0);
    const text = JSON.stringify(events);
    expect(text).not.toMatch(/@|item_name|"name"|email|phone|address/i);
  });

  test("拒绝非必要后不加载；页脚 Cookie settings 可重新打开并撤回", async ({ page }) => {
    const hits = await stubGtag(page);
    await page.goto("/search?q=fan");
    await page.getByRole("button", { name: "Reject non-essential" }).click();
    await page.reload();
    await expect(banner(page)).toBeHidden();
    await page.waitForLoadState("networkidle");
    expect(hits).toHaveLength(0);

    await page.getByRole("button", { name: "Cookie settings" }).click();
    const dialog = page.getByRole("dialog", { name: "Cookie preferences" });
    await expect(dialog).toBeVisible();
    await expect(dialog.getByLabel("Strictly necessary")).toBeDisabled();
    await page.keyboard.press("Escape");
    await expect(dialog).toBeHidden();
  });

  test("GPC：显示已识别，广告类锁定关闭，回写请求带 Sec-GPC", async ({ page, context }) => {
    await context.setExtraHTTPHeaders({ "Sec-GPC": "1" });
    await page.addInitScript(() => Object.defineProperty(Navigator.prototype, "globalPrivacyControl", { get: () => true }));
    await page.goto("/");
    await expect(page.getByTestId("gpc-notice")).toBeVisible();
    await page.getByRole("button", { name: "Manage preferences" }).click();
    await expect(page.getByLabel("Advertising")).toBeDisabled();
    await expect(page.getByLabel("Advertising")).not.toBeChecked();
    const consentPost = page.waitForRequest((r) => r.url().includes("/api/buyer/v1/privacy/consents") && r.method() === "POST");
    await page.getByRole("button", { name: "Save choices" }).click();
    const req = await consentPost;
    expect(req.headers()["sec-gpc"]).toBe("1");
    expect(req.postDataJSON()).toMatchObject({ advertising: false });
  });

  test("结算页即使已同意分析也不加载 gtag", async ({ page }) => {
    const hits = await stubGtag(page);
    await page.goto("/search?q=fan");
    await page.getByRole("button", { name: "Accept all" }).click();
    if (MOCK) await expect.poll(() => hits.length).toBeGreaterThan(0);
    hits.length = 0;
    await page.goto("/checkout");
    await page.waitForLoadState("networkidle");
    expect(hits).toHaveLength(0);
    expect(await page.evaluate(() => typeof (window as { gtag?: unknown }).gtag)).toBe("undefined");
  });
});

const LEGAL_PATHS = [
  ["/policies/privacy", "Privacy Policy"],
  ["/policies/terms", "Terms of Use"],
  ["/policies/returns", "Returns & Refunds"],
  ["/policies/shipping", "Shipping Policy"],
  ["/policies/notice-at-collection", "Notice at Collection"],
  ["/policies/accessibility", "Accessibility Statement"],
  ["/privacy-choices", "Your Privacy Choices"],
  ["/contact", "Contact Us"],
] as const;

test.describe("法律与政策页面（已上线：开关默认打开，迁移 V202612217201）", () => {
  test("每页 200、无草稿横幅与 [LEGAL REVIEW] 占位、可被收录；页脚有政策链接与 Your Privacy Choices", async ({ page }) => {
    for (const [path, title] of LEGAL_PATHS) {
      const res = await page.goto(path);
      expect(res?.status(), path).toBe(200);
      const article = page.getByRole("article");
      await expect(page.getByRole("heading", { level: 1, name: title })).toBeVisible();
      await expect(article.getByText(/^Last updated: /)).toBeVisible();
      await expect(article.getByTestId("legal-draft-banner")).toHaveCount(0);
      await expect(article).not.toContainText("[LEGAL REVIEW]");
      await expect(article).not.toContainText("pending legal review");
      expect(await page.locator('meta[name="robots"]').count(), path).toBe(0);
      await expect(article.locator('a[href^="mailto:"]').first()).toBeVisible();
    }
    const footer = page.getByRole("contentinfo");
    await expect(footer.getByRole("link", { name: "Your Privacy Choices" })).toBeVisible();
    await expect(footer.getByRole("link", { name: "Terms of Use" })).toHaveAttribute("href", "/policies/terms");
    await expect(page.getByRole("button", { name: "Cookie settings" })).toBeVisible();
  });

  test("隐私选择页：游客可直接退出出售 / 共享，访问 / 删除须登录", async ({ page }) => {
    await page.goto("/privacy-choices");
    await expect(page.getByRole("link", { name: "Sign in with a one-time email code" })).toBeVisible();
    await expect(page.getByRole("button", { name: /Opt out of sale and sharing|Confirm opt-out/ })).toBeVisible();
  });

  test("登录页的条款链接指向已上线的政策页", async ({ page }) => {
    await page.goto("/login");
    const main = page.getByRole("main");
    await expect(main.getByRole("link", { name: "Terms of Use" })).toHaveAttribute("href", "/policies/terms");
    await expect(main.getByRole("link", { name: "Privacy Policy" })).toHaveAttribute("href", "/policies/privacy");
    await expect(main.getByRole("link", { name: "Notice at Collection" })).toHaveAttribute("href", "/policies/notice-at-collection");
  });
});

