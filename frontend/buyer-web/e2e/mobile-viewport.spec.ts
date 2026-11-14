import { randomUUID } from "node:crypto";
import { devices, expect, test, type APIRequestContext, type Locator, type Page } from "@playwright/test";
import { adminContext, BACKEND } from "./support/admin";
import { addAddress, buyerGet, buyerLogin, MAILPIT } from "./support/buyer";
import { seedShop, teardownShop, type SeededShop } from "./support/seed";

/**
 * 手机视口（功能验证 D，变更 iteration-5 #395；iPhone 14 视口）。缺省 Chromium 引擎（CI 不装 WebKit）；
 * `E2E_MOBILE_BROWSER=webkit` 改用 WebKit（先 `npx playwright install webkit`，iteration-5 #766）。
 * 遮挡用几何断言，不靠目测：元素滚进视口后，中心点最上层元素必须是它或它的子孙；横向不溢出。截图附在报告里。
 */
const { defaultBrowserType: _ignored, ...iphone } = devices["iPhone 14"];

const ENGINE = process.env.E2E_MOBILE_BROWSER === "webkit" ? "webkit" : "chromium";

test.use({ ...iphone, browserName: ENGINE });

test.describe("手机视口", () => {
  test.skip(!BACKEND || !MAILPIT || !process.env.E2E_BASE_URL, "需要真实后端：E2E_BACKEND_URL、E2E_ADMIN_PASSWORD、E2E_BASE_URL、E2E_MAILPIT_URL");

  let api: APIRequestContext;
  let shop: SeededShop;

  test.beforeAll(async () => {
    test.skip(test.info().project.name !== "mobile", "只在 mobile 项目跑一次");
    test.setTimeout(180_000);
    api = await adminContext();
    shop = await seedShop(api);
  });

  test.afterAll(async () => {
    if (api) await teardownShop(api, shop);
    await api?.dispose();
  });

  async function notCovered(l: Locator, what: string) {
    await l.scrollIntoViewIfNeeded();
    const clear = await l.evaluate((el) => {
      const r = el.getBoundingClientRect();
      const top = document.elementFromPoint(r.left + r.width / 2, r.top + r.height / 2);
      return { ok: !!top && (top === el || el.contains(top) || top.contains(el)), by: top?.outerHTML.slice(0, 120), y: r.top, h: innerHeight };
    });
    expect(clear.ok, `${what} 被遮挡：${JSON.stringify(clear)}`).toBe(true);
  }

  async function noOverflow(page: Page, what: string) {
    const r = await page.evaluate(() => {
      const width = document.documentElement.clientWidth;
      const wide = [...document.querySelectorAll("body *")]
        .filter((e) => e.getBoundingClientRect().right > width + 0.5 && getComputedStyle(e).position !== "fixed")
        .slice(-3)
        .map((e) => `${e.tagName}.${String(e.className).slice(0, 60)} "${(e.textContent ?? "").slice(0, 40)}"`);
      return { over: document.documentElement.scrollWidth - width, wide };
    });
    expect(r.over, `${what} 横向溢出 ${r.over}px：${r.wide.join(" | ")}`).toBeLessThanOrEqual(0);
  }

  async function shot(page: Page, name: string) {
    const body = await page.screenshot({ fullPage: false });
    await test.info().attach(name, { body, contentType: "image/png" });
    if (process.env.E2E_SHOT_DIR) await page.screenshot({ path: `${process.env.E2E_SHOT_DIR}/${name}.png` });
  }

  const tabBar = (page: Page) => page.getByRole("navigation", { name: "Main" });

  test("同意横幅压在标签栏上，自身按钮可点；关闭后标签栏可点，页脚不被挡", async ({ page }) => {
    await page.goto("/");
    const banner = page.getByRole("button", { name: "Reject non-essential" });
    await expect(banner).toBeVisible();
    await notCovered(banner, "同意横幅的按钮");
    await shot(page, "01-consent-banner");
    await banner.click();
    await expect(tabBar(page)).toBeVisible();
    await notCovered(tabBar(page).getByRole("link", { name: "Cart" }), "标签栏 Cart");
    await noOverflow(page, "首页");
    await shot(page, "02-home-tabbar");
    // 页脚最后的链接滚到底后不能被固定的标签栏挡住
    await page.evaluate(() => window.scrollTo(0, document.body.scrollHeight));
    await page.waitForTimeout(200);
    const links = page.getByRole("contentinfo").getByRole("link");
    const last = links.last();
    const box = await last.boundingBox();
    const bar = await tabBar(page).boundingBox();
    expect(box!.y + box!.height, "页脚最后一个链接在标签栏之上").toBeLessThanOrEqual(bar!.y + 1);
    await shot(page, "03-footer-bottom");
  });

  test("标签栏跳转；手机不显示顶栏邮编；详情页限购与加购可见", async ({ page }) => {
    await page.goto("/");
    await page.getByRole("button", { name: "Reject non-essential" }).click();
    await expect(page.getByRole("button", { name: "Set delivery ZIP" })).toBeHidden();
    await tabBar(page).getByRole("link", { name: "Categories" }).click();
    await expect(page).toHaveURL(/\/c$/);
    await expect(tabBar(page).getByRole("link", { name: "Categories" })).toHaveAttribute("aria-current", "page");
    await noOverflow(page, "类目页");

    await buyerLogin(page, `e2e.mobile.${randomUUID().slice(0, 8)}@example.test`);
    await addAddress(page);
    const family = await buyerGet(page, `/api/buyer/v1/product-families/${shop.familyId}`);
    await page.goto(family.canonicalUrl);
    const main = page.locator("#main");
    await expect(main.getByTestId("purchase-limit")).toContainText("Limit 3 per customer");
    await notCovered(main.getByTestId("purchase-limit"), "限购提示");
    await notCovered(main.getByRole("button", { name: "Add to cart" }), "加入购物车");
    await notCovered(main.getByRole("button", { name: "Buy now" }), "立即购买");
    await noOverflow(page, "详情页");
    await shot(page, "04-pdp-limit");

    await main.getByRole("region", { name: "Service options" }).getByRole("checkbox", { name: shop.serviceTitle }).check();
    await main.getByRole("button", { name: "Add to cart" }).click();
    await expect(main.getByRole("status").filter({ hasText: "Added to your cart." })).toBeVisible();

    await page.goto("/cart");
    const checkout = page.getByRole("button", { name: "Check out" });
    await expect(checkout).toBeEnabled();
    await notCovered(checkout, "去结算");
    await noOverflow(page, "购物车");
    await shot(page, "05-cart");

    await checkout.click();
    await expect(page).toHaveURL(/\/checkout\?sid=/);
    await expect(tabBar(page)).toHaveCount(0);
    const slot = page.getByRole("group", { name: new RegExp(`Pick a time for ${shop.serviceTitle}`) }).locator("input[type=radio]:not([disabled])").last();
    await notCovered(slot, "时段");
    await slot.click();
    await expect(slot).toBeChecked();
    await noOverflow(page, "结算页");
    await shot(page, "06-checkout-slot");
    await notCovered(page.getByRole("complementary", { name: "Order summary" }).getByRole("button", { name: "Pay" }), "付款按钮");
    await shot(page, "07-checkout-pay");

    await page.goto("/account/messages");
    await expect(page.getByRole("heading", { level: 1, name: "Messages" })).toBeVisible();
    await noOverflow(page, "消息中心");
    await shot(page, "08-messages");
    // 消息中心翻到底，标签栏不挡最后一项
    await page.evaluate(() => window.scrollTo(0, document.body.scrollHeight));
    await page.waitForTimeout(200);
    await shot(page, "09-messages-bottom");
    await page.goto("/account");
    await noOverflow(page, "账户页");
    await shot(page, "10-account");
  });
});
