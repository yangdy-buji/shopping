import { randomUUID } from "node:crypto";
import { expect, test, type APIRequestContext, type Page } from "@playwright/test";
import { adminContext, BACKEND, call, seedProduct, type SeededProduct } from "./support/admin";
import { addAddress, buyerGet, buyerLogin, buyerPost, MAILPIT } from "./support/buyer";
import { advanceTracking, CHANNELS_READY, paySucceeded } from "./support/channels";

/**
 * 取消订单与退货申请的页面流（迭代 3 切片 6，真实后端，不用替身；首版）：
 * 1. 冷静期内一键取消：付款后的订单详情页显示“Cancel order”→ 点击后提示原路退款 → 售后拦截并经 stripe-mock 退款，页面显示 Refunded
 * 2. 退货申请：订单经后台打单（easypost-mock 面单）、扫码出库、模拟轨迹签收 → 详情页“Return or refund”→ 选原因与预付面单提交
 *    → 售后详情页显示已批准并可打印退货面单
 *
 * 需要：同 checkout.spec（E2E_BACKEND_URL、E2E_ADMIN_PASSWORD、E2E_BASE_URL 经网关的买家站、E2E_MAILPIT_URL），另加
 * support/channels.ts 的 E2E_STRIPE_WEBHOOK_SECRET、E2E_EASYPOST_MOCK_URL、E2E_COMPOSE_PROJECT。任一缺失时跳过。
 * stripe-mock 下每次提交的同步确认都记一次付款失败（迭代 2 #104）：本文件每个项目 2 单，计数由 global-setup 每轮清理（support/channels.ts，变更 iteration-5 #455）。
 */
test.describe("取消订单与退货", () => {
  test.skip(
    !BACKEND || !MAILPIT || !process.env.E2E_BASE_URL || !CHANNELS_READY,
    "需要真实后端与本地模拟渠道：E2E_BACKEND_URL、E2E_ADMIN_PASSWORD、E2E_BASE_URL、E2E_MAILPIT_URL、E2E_STRIPE_WEBHOOK_SECRET、E2E_EASYPOST_MOCK_URL、E2E_COMPOSE_PROJECT",
  );
  test.describe.configure({ mode: "serial" });

  let api: APIRequestContext;
  let p: SeededProduct;

  test.beforeAll(async () => {
    test.setTimeout(60_000);
    api = await adminContext();
    p = await seedProduct(api);
  });

  test.afterAll(async () => {
    await api?.dispose();
  });

  test("冷静期内一键取消，页面显示已退款", async ({ page }) => {
    test.setTimeout(120_000);
    await buyerLogin(page, `e2e.cancel.${randomUUID().slice(0, 8)}@example.test`);
    await addAddress(page);
    const orderNo = await placeAndPay(page, p.offerId);

    await page.goto(`/orders/${orderNo}`);
    await page.getByRole("button", { name: "Cancel order" }).click();
    // 取消先就地确认一次（变更 iteration-5 #838）
    await page.getByRole("button", { name: "Yes, cancel it" }).click();
    await expect(page.getByRole("status")).toContainText("Your refund will go back to your original payment method");
    // 售后拦截 → stripe-mock 原路退款 → 子单关闭；页面刷新后显示 Refunded，不再有取消按钮
    await expect
      .poll(async () => (await buyerGet(page, `/api/buyer/v1/orders/${orderNo}`)).status, { timeout: 60_000 })
      .toBe("CLOSED");
    await page.reload();
    await expect(page.getByText("Refunded", { exact: true })).toBeVisible();
    await expect(page.getByRole("button", { name: "Cancel order" })).toHaveCount(0);
  });

  test("签收后申请退货：政策内自动批准并可打印退货面单", async ({ page }) => {
    test.setTimeout(180_000);
    await buyerLogin(page, `e2e.return.${randomUUID().slice(0, 8)}@example.test`);
    await addAddress(page);
    const orderNo = await placeAndPay(page, p.offerId);
    await shipAndDeliver(page, orderNo);

    await page.goto(`/orders/${orderNo}`);
    await page.getByRole("link", { name: "Return or refund" }).first().click();
    await expect(page).toHaveURL(/\/orders\/.+\/return\?item=/);
    await expect(page.getByRole("heading", { level: 1, name: "Return or refund" })).toBeVisible();
    await page.getByLabel("Reason").selectOption("NO_LONGER_NEEDED");
    await expect(page.getByRole("radio", { name: "Print a prepaid label" })).toBeChecked();
    await expect(page.getByLabel("Refund estimate")).toContainText("$");
    await page.getByRole("button", { name: "Submit request" }).click();

    await expect(page).toHaveURL(/\/returns\/[^/]+$/);
    await expect(page.getByRole("heading", { level: 1, name: "Approved · ship your return" })).toBeVisible();
    await expect(page.getByRole("button", { name: "Print return label" })).toBeVisible({ timeout: 30_000 });
  });

  /** 加购 → 结算 → 提交（stripe-mock 同步确认为固定样例）→ 自签 payment_intent.succeeded → 待发货；返回子单号。 */
  async function placeAndPay(page: Page, offerId: string): Promise<string> {
    await buyerPost(page, "/api/buyer/v1/cart/items", { offerId, quantity: "1" });
    const cart = await buyerGet(page, "/api/buyer/v1/cart");
    const ids = Object.values(cart.components as Record<string, { type: string; data: { cartItemId: string } }>)
      .filter((c) => c.type === "line")
      .map((c) => c.data.cartItemId);
    const session = await buyerPost(page, "/api/buyer/v1/checkout/sessions", { source: "FROM_CART", cartItemIds: ids });
    const pay = session.components.summary.data.payAmount;
    const submitted = await buyerPost(page, `/api/buyer/v1/checkout/sessions/${session.sid}/submit`, {
      expectVersion: session.version,
      submitToken: session.components.submitBar.data.submitToken,
      expectedPayAmount: pay,
      paymentMethod: { methodType: "CARD", confirmationRef: `ctoken_e2e_${randomUUID().slice(0, 8)}` },
    });
    await paySucceeded(process.env.E2E_BASE_URL!, submitted.parentOrderNo, pay.amount);
    const orderNo = submitted.orderNos[0] as string;
    await expect
      .poll(async () => (await buyerGet(page, `/api/buyer/v1/orders/${orderNo}`)).status, { timeout: 30_000 })
      .toBe("WAIT_SHIP");
    return orderNo;
  }

  /** 后台人工打单（不等自动打单冷静期）→ 扫码出库 → 模拟轨迹揽收、签收（模拟服务自签投递到网关）。 */
  async function shipAndDeliver(buyer: Page, orderNo: string) {
    let deliveryNo: string | undefined;
    await expect
      .poll(async () => {
        const rows = await call(api, "GET", `/api/admin/v1/fulfillment/deliveries?tab=ALL&keyword=${orderNo}`);
        deliveryNo = rows.items?.[0]?.deliveryNo;
        return deliveryNo;
      })
      .toBeTruthy();
    const outcomes = await call(api, "POST", "/api/admin/v1/fulfillment/labels/batch", { deliveryNos: [deliveryNo] });
    expect(outcomes[0].success, JSON.stringify(outcomes[0])).toBeTruthy();
    const packages = (await call(api, "GET", `/api/admin/v1/fulfillment/orders/${orderNo}/packages`)) as Array<{
      direction: string;
      trackingNo?: string;
    }>;
    const trackingNo = packages.find((x) => x.direction === "OUTBOUND" && x.trackingNo)!.trackingNo!;
    await call(api, "POST", "/api/admin/v1/fulfillment/outbound/scan", { trackingNo });
    expect(await advanceTracking(trackingNo, "in_transit")).toBe(200);
    expect(await advanceTracking(trackingNo, "delivered")).toBe(200);
    await expect
      .poll(async () => (await buyerGet(buyer, `/api/buyer/v1/orders/${orderNo}`)).statusText, { timeout: 30_000 })
      .toBe("Delivered");
  }
});
