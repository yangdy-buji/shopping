import { expect, test, type Page } from "@playwright/test";
import { ADMIN_STATE, BACKEND, totp } from "./support/admin";
import { expectHealthy, watch } from "./support/walk";

/**
 * 管理后台最小 E2E 与走查（功能验证 D，变更 iteration-5 #394；真实后端，只在 desktop 跑）。
 * 地址 E2E_ADMIN_URL（缺省 E2E_BACKEND_URL，8001 网关同时提供 admin-web 与 /api/admin）。
 * 登录用例每轮消耗一次登录配额（限频窗口 15 分钟），其余用例复用 global-setup 保存的会话。
 */
const ADMIN_URL = process.env.E2E_ADMIN_URL ?? BACKEND;
const NEEDS = "需要真实后端：E2E_BACKEND_URL、E2E_ADMIN_PASSWORD";

// 失败产物不能带密码：trace 与 error-context 的页面快照都会记录输入框的值（只能写在文件顶层）
test.use({ trace: "off" });

test.describe("管理后台", () => {
  test.skip(!BACKEND, NEEDS);
  test.skip(({ isMobile }) => isMobile, "管理后台只走桌面");
  test.use({ baseURL: ADMIN_URL, viewport: { width: 1440, height: 900 } });

  test.describe("登录", () => {
    test("邮箱 + 密码 + TOTP 进入工作台", async ({ browser }) => {
      const secret = process.env.E2E_ADMIN_TOTP_SECRET;
      test.skip(!secret, "需要 E2E_ADMIN_TOTP_SECRET");
      test.setTimeout(60_000);
      // 同一个 TOTP 码不能用两次（防重放）：global-setup 可能刚用过，等到下一个 30 秒窗口再取码
      await new Promise((r) => setTimeout(r, 30_000 - (Date.now() % 30_000) + 500));
      const ctx = await browser.newContext({ baseURL: ADMIN_URL });
      const page = await ctx.newPage();
      await page.goto("/login");
      await page.getByLabel("邮箱").fill(process.env.E2E_ADMIN_EMAIL ?? "admin@example.test");
      await page.getByLabel("密码").fill(process.env.E2E_ADMIN_PASSWORD!);
      await page.getByLabel("动态验证码（TOTP）").fill(totp(secret!));
      await page.getByRole("button", { name: /登\s?录/ }).click();
      try {
        await expect(page.getByRole("heading", { name: "工作台" })).toBeVisible();
      } finally {
        // 自建的上下文关掉后不留页面快照
        await ctx.close();
      }
    });
  });

  test.describe("已登录", () => {
    test.use({ storageState: ADMIN_STATE });

    async function open(page: Page, path: string) {
      const w = watch(page);
      await page.goto(path);
      return w;
    }

    test("工作台：待办与核心指标", async ({ page }) => {
      const w = await open(page, "/");
      await expect(page.getByRole("heading", { name: "工作台" })).toBeVisible();
      await expect(page.getByText(/^待办 · /).first()).toBeVisible();
      await expect(page.getByText("近 7 日", { exact: true })).toBeVisible();
      await expectHealthy(page, w, "工作台", { rawCodes: false });
    });

    test("支付与退款、退款异常", async ({ page }) => {
      const w = await open(page, "/payment/ops");
      await expect(page.getByText("支付与退款", { exact: true }).first()).toBeVisible();
      await expectHealthy(page, w, "支付与退款", { rawCodes: false });
      await page.goto("/payment/refund-exceptions");
      await expect(page.getByText("退款异常", { exact: true }).first()).toBeVisible();
      await expectHealthy(page, w, "退款异常", { rawCodes: false });
    });

    test("核销台：门店可搜索，无码时查券禁用", async ({ page }) => {
      const w = await open(page, "/fulfillment/vouchers");
      await expect(page.getByText("核销台", { exact: true }).first()).toBeVisible();
      await expect(page.getByRole("button", { name: /查\s?券/ })).toBeDisabled();
      await page.getByRole("combobox", { name: "门店" }).click();
      await page.getByRole("combobox", { name: "门店" }).fill("Yuanyuan");
      await expect(page.locator(".ant-select-item-option", { hasText: "Yuanyuan Service Center" })).toBeVisible();
      await expectHealthy(page, w, "核销台", { rawCodes: false });
    });

    test("隐私与同意：四个页签", async ({ page }) => {
      const w = await open(page, "/privacy");
      for (const tab of ["权利请求", "法律保留", "同意记录", "个人数据清单"]) {
        await page.getByRole("tab", { name: tab }).click();
        await expect(page.getByRole("tab", { name: tab })).toHaveAttribute("aria-selected", "true");
        await expectHealthy(page, w, `隐私与同意 / ${tab}`, { rawCodes: false });
      }
    });

    test("参数与功能开关", async ({ page }) => {
      const w = await open(page, "/system/config");
      await expect(page.getByText("参数与功能开关", { exact: true }).first()).toBeVisible();
      await expect(page.locator("table").first()).toBeVisible();
      await expectHealthy(page, w, "参数与开关", { rawCodes: false });
    });

    test("搜索运营", async ({ page }) => {
      const w = await open(page, "/search-ops");
      await expect(page.getByText(/OpenSearch/).first()).toBeVisible();
      await expectHealthy(page, w, "搜索运营", { rawCodes: false });
    });

    /** 其余页面：能打开、不报错。notification/templates 的正文本来就显示 {{变量}}。 */
    const PAGES: [string, string, { badText?: boolean }?][] = [
      ["/fulfillment/credentials", "凭证池"],
      ["/fulfillment/work-orders", "服务工单"],
      ["/system/skill-releases", "发品技能包"],
      ["/system/jobs", "定时任务"],
      ["/settlement/tax", "税务配置"],
      ["/notification/templates", "模板", { badText: false }],
      ["/payment/disputes", "拒付"],
      ["/cs/complaints", "投诉"],
      ["/customer-reviews", "评价"],
      ["/listing/rules", "合规规则库"],
      ["/listing/inspection", "巡检"],
      ["/tags", "标签与扩展属性"],
      ["/cs/settings", "队列与时限"],
    ];
    for (const [path, text, opts] of PAGES) {
      test(`页面：${path}`, async ({ page }) => {
        const w = await open(page, path);
        await expect(page.locator("main")).toContainText(text);
        await expectHealthy(page, w, path, { rawCodes: false, ...opts });
      });
    }
  });
});
