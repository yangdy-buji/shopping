import { randomUUID } from "node:crypto";
import { expect, test, type APIRequestContext } from "@playwright/test";
import { adminContext, BACKEND } from "./support/admin";
import { addAddress, buyerGet, buyerLogin, buyerPost, MAILPIT } from "./support/buyer";
import { CHANNELS_READY, paySucceeded } from "./support/channels";
import { seedShop, teardownShop, type SeededShop } from "./support/seed";
import { expectHealthy, watch } from "./support/walk";

/**
 * 买家端关键页面走查（功能验证 D，变更 iteration-5 #394；真实后端、真实浏览器，只在 desktop 跑）。
 * 已保存的卡（需要真实 Stripe）与 FTC 延迟卡片（需要发货期限快进，见 scripts/demo/iteration-6/ftc-delay.py）只把那一个接口替换成固定数据，核对渲染。
 */
test.describe("买家端走查", () => {
  test.skip(
    !BACKEND || !MAILPIT || !process.env.E2E_BASE_URL || !CHANNELS_READY,
    "需要真实后端与本地模拟渠道：E2E_BACKEND_URL、E2E_ADMIN_PASSWORD、E2E_BASE_URL、E2E_MAILPIT_URL、E2E_STRIPE_WEBHOOK_SECRET、E2E_EASYPOST_MOCK_URL、E2E_COMPOSE_PROJECT",
  );
  test.skip(({ isMobile }) => isMobile, "走查只跑桌面；手机视口见 mobile-viewport.spec");

  let api: APIRequestContext;
  let shop: SeededShop;

  test.beforeAll(async () => {
    test.setTimeout(180_000);
    api = await adminContext();
    shop = await seedShop(api);
  });

  test.afterAll(async () => {
    if (api) await teardownShop(api, shop);
    await api?.dispose();
  });

  test("详情、购物车、结算、订单、账户与公开页面", async ({ page }) => {
    test.setTimeout(300_000);
    const w = watch(page);
    const reject = async () => {
      const b = page.getByRole("button", { name: "Reject non-essential" });
      if (await b.isVisible().catch(() => false)) await b.click();
    };

    await buyerLogin(page, `e2e.walk.${randomUUID().slice(0, 8)}@example.test`);
    await addAddress(page);
    const family = await buyerGet(page, `/api/buyer/v1/product-families/${shop.familyId}`);

    await test.step("详情页：预估到手价、邮编预计送达、限购、服务卡片、收藏", async () => {
      await page.goto(family.canonicalUrl);
      await reject();
      const main = page.locator("#main");
      await expect(main.getByTestId("unit-price")).toHaveText("Price: $199.00");
      await expect(main.getByTestId("estimated-price")).toContainText("$");
      await expect(main.getByTestId("purchase-limit")).toContainText("Limit 3 per customer");
      await expect(main.getByRole("region", { name: "Service options" })).toContainText(shop.serviceTitle);
      await main.getByRole("textbox", { name: "ZIP code", exact: true }).fill("80202");
      await main.getByTestId("delivery-estimate").getByRole("button", { name: "Check" }).click();
      await expect(main.getByTestId("delivery-estimate").getByRole("status")).toContainText("Arrives");
      expect(w.problems, "详情页接口").toEqual([]);
      await main.getByTestId("favorite-button").click();
      await expect(main.getByTestId("favorite-button")).toHaveText("Saved to favorites");
      await expectHealthy(page, w, "详情页");
    });

    await test.step("券：领券中心领券后到券包", async () => {
      await buyerPost(page, "/api/buyer/v1/coupons/claim", { templateId: shop.templateId, requestId: `walk-${shop.tag}` });
      await page.goto("/account/coupons");
      await expect(page.getByRole("heading", { level: 1, name: "Your coupons" })).toBeVisible();
      await expect(page.locator("main")).toContainText(`$5`);
      await expectHealthy(page, w, "券包");
      await page.goto("/coupons");
      await expect(page.getByRole("heading", { level: 1, name: "Coupon center" })).toBeVisible();
      await expectHealthy(page, w, "领券中心");
    });

    await test.step("购物车：凑单提示、服务行", async () => {
      await page.goto(family.canonicalUrl);
      const main = page.locator("#main");
      const svc = main.getByRole("region", { name: "Service options" });
      await svc.getByRole("checkbox", { name: shop.serviceTitle }).check();
      await main.getByRole("button", { name: "Add to cart" }).click();
      await expect(main.getByRole("status").filter({ hasText: "Added to your cart." })).toBeVisible();
      await page.goto("/cart");
      await expect(page.getByTestId("cart-subtotal")).toBeVisible();
      await expect(page.getByRole("list", { name: "Services" })).toContainText(shop.serviceTitle);
      // 满 300 减 30 还差金额（满 150 已达到）
      await expect(page.getByRole("list", { name: "Promotions" }).or(page.locator("main")).first()).toContainText(/\$\d/);
      await expectHealthy(page, w, "购物车");
    });

    let sid = "";
    await test.step("结算：已保存的卡（固定数据）、PayPal 按钮、选时段", async () => {
      await page.route("**/api/buyer/v1/payment-methods", (route) =>
        route.request().method() === "GET"
          ? route.fulfill({
              status: 200,
              contentType: "application/json",
              body: JSON.stringify([{ id: "pm_1", brand: "visa", last4: "4242", expMonth: 12, expYear: 2030, isDefault: true }]),
            })
          : route.continue(),
      );
      await page.goto("/cart");
      await page.getByRole("button", { name: "Check out" }).click();
      await expect(page).toHaveURL(/\/checkout\?sid=/);
      sid = new URL(page.url()).searchParams.get("sid")!;
      const services = page.getByRole("region", { name: /Delivery & installation services/ });
      await expect(services).toBeVisible();
      const picker = services.getByRole("group", { name: new RegExp(`Pick a time for ${shop.serviceTitle}`) });
      // 受控单选框：选中要等 HOLD_SLOT 返回，check() 的立即校验会失败
      // 同一区域的时段是共享的，反复运行时靠前的时段可能被占满：选最后一个可选的（本次种子的产能）
      const slot = picker.locator("input[type=radio]:not([disabled])").last();
      await slot.click();
      await expect(slot).toBeChecked();
      await expect(services).toContainText("We'll hold this time while you check out.");
      await page.getByTestId("pay-with").getByRole("radio", { name: "PayPal" }).check();
      await expect(page.getByTestId("paypal-button").or(page.getByTestId("paypal-sdk-buttons")).first()).toBeVisible();
      await page.getByTestId("pay-with").getByRole("radio", { name: "Card" }).check();
      await expectHealthy(page, w, "结算");
      await page.unroute("**/api/buyer/v1/payment-methods");
    });

    let orderNo = "";
    let parent = "";
    await test.step("下单付款 → 订单详情：收据、再次购买、FTC 延迟卡片（固定数据）", async () => {
      const s = await buyerGet(page, `/api/buyer/v1/checkout/sessions/${sid}`);
      const pay = s.components.summary.data.payAmount;
      const submitted = await buyerPost(page, `/api/buyer/v1/checkout/sessions/${sid}/submit`, {
        expectVersion: s.version,
        submitToken: s.components.submitBar.data.submitToken,
        expectedPayAmount: pay,
        paymentMethod: { methodType: "CARD", confirmationRef: `ctoken_e2e_${randomUUID().slice(0, 8)}` },
      });
      parent = submitted.parentOrderNo;
      orderNo = submitted.orderNos[0];
      await paySucceeded(process.env.E2E_BASE_URL!, parent, pay.amount);
      await expect.poll(async () => (await buyerGet(page, `/api/buyer/v1/orders/${orderNo}`)).status, { timeout: 60_000 }).toBe("WAIT_SHIP");
      await page.route(`**/api/buyer/v1/orders/${orderNo}/delay-notices`, (route) =>
        route.fulfill({
          status: 200,
          contentType: "application/json",
          body: JSON.stringify([
            {
              seq: 2,
              outcome: "PENDING",
              originalShipBy: "2026-11-01",
              newShipBy: "2026-11-20",
              consentRequired: true,
              respondable: true,
              canCancel: true,
              consentDeadlineAt: "2026-11-10T00:00:00Z",
            },
          ]),
        }),
      );
      await page.goto(`/orders/${orderNo}`);
      await expect(page.getByRole("region", { name: "Shipping delay" })).toContainText("Action needed");
      await expect(page.getByRole("button", { name: "Buy it again" })).toBeVisible();
      await expect(page.getByRole("link", { name: /receipt/i })).toBeVisible();
      await expect(page.getByRole("link", { name: "File a complaint" })).toBeVisible();
      await expectHealthy(page, w, "订单详情");
      await page.unroute(`**/api/buyer/v1/orders/${orderNo}/delay-notices`);
      await page.goto(`/orders/receipt/${parent}`);
      await expect(page.getByRole("article", { name: "Receipt" })).toContainText(parent);
      await expect(page.getByLabel("Receipt totals")).toContainText("$");
      await expectHealthy(page, w, "收据");
      await page.goto("/orders");
      await expect(page.getByRole("heading", { level: 1, name: "Your orders" })).toBeVisible();
      await expect(page.locator("main")).toContainText(shop.title);
      await expectHealthy(page, w, "订单列表");
    });

    await test.step("再次购买回到购物车", async () => {
      await page.goto(`/orders/${orderNo}`);
      await page.getByRole("button", { name: "Buy it again" }).click();
      await expect(page).toHaveURL(/\/cart/);
      await expect(page.locator("main")).toContainText(shop.title);
    });

    await test.step("消息中心、偏好中心", async () => {
      await page.goto("/account/messages");
      await expect(page.getByRole("heading", { level: 1, name: "Messages" })).toBeVisible();
      await expectHealthy(page, w, "消息中心");
      await page.goto("/account/notifications");
      await expect(page.getByRole("heading", { level: 1, name: "Email preferences" })).toBeVisible();
      await expectHealthy(page, w, "偏好中心");
    });

    await test.step("帮助中心、投诉、举报、收藏与到货", async () => {
      await page.goto("/help");
      await expectHealthy(page, w, "帮助中心");
      await page.goto("/help/return-an-item");
      await expectHealthy(page, w, "帮助文章");
      await page.goto(`/account/cases/complaint?orderNo=${orderNo}`);
      await expect(page.getByRole("form", { name: "Complaint form" })).toBeVisible();
      await expectHealthy(page, w, "投诉表单");
      await page.goto(`/report?offerId=${shop.offerId}`);
      await expect(page.getByRole("form", { name: "Report form" })).toBeVisible();
      await expectHealthy(page, w, "举报表单");
      const oos = await buyerGet(page, `/api/buyer/v1/product-families/${shop.outOfStock.familyId}`);
      await expect
        .poll(
          async () => {
            await page.goto(oos.canonicalUrl);
            return page.locator("#main").getByTestId("availability").innerText();
          },
          { timeout: 30_000, intervals: [2_000] },
        )
        .toBe("Currently unavailable");
      await page.locator("#main").getByRole("button", { name: "Email me when it's back" }).click();
      await expect(page.locator("#main").getByTestId("stock-alert")).toContainText("We'll email you when this item is back in stock.");
      await page.goto("/account/favorites");
      await expect(page.locator("main")).toContainText(shop.title);
      await expect(page.locator("main")).toContainText(shop.outOfStock.title);
      await expectHealthy(page, w, "收藏与到货");
    });
  });
});
