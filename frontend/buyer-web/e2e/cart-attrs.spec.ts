import { randomUUID } from "node:crypto";
import { expect, test, type Page } from "@playwright/test";
import { adminContext, BACKEND, call } from "./support/admin";
import { addAddress, buyerGet, buyerLogin, buyerPost, MAILPIT } from "./support/buyer";
import { CHANNELS_READY, paySucceeded } from "./support/channels";
import { seedShop, teardownShop } from "./support/seed";
import { checkoutPage } from "../src/lib/trade.fixture";

/**
 * 购物车行内补选必选属性（变更 iteration-5 #410），桌面与手机视口各跑一遍：接口用 page.route 给固定组件树（与 CartPageAssembler 同形），
 * 不依赖后端；手机上不能横向溢出，选择框与保存按钮要在视口内。
 * 真实链路：接口层在 TradeChainIntegrationTest Order 8；页面 + 真实后端见文件末尾的用例（变更 iteration-5 #431，要 E2E_BACKEND_URL 等，缺失时跳过）。
 */
const usd = (amount: string) => ({ amount, currency: "USD" });

function cart(unresolved: string[], extAttrs: Record<string, string>) {
  const attrOptions = [
    {
      code: "plat.packing_slip",
      label: "Packing slip",
      required: true,
      values: [
        { value: "STANDARD", label: "Standard packing slip" },
        { value: "GIFT", label: "Gift packing slip (no prices)" },
      ],
    },
  ];
  return {
    pageCode: "CART",
    version: 3,
    requestSeq: 0,
    components: {
      "shop:1": { id: "shop:1", type: "shopGroup", data: { sellerId: "1", shopName: "VS Goods" }, actions: [] },
      "line:101": {
        id: "line:101",
        type: "line",
        data: {
          lineKey: "101",
          cartItemId: "101",
          offerId: "7001",
          title: "A very long product title that has to wrap nicely on a narrow phone screen",
          saleAttrs: ["White"],
          extAttrs,
          attrOptions,
          unresolvedAttrs: unresolved,
          quantity: "1",
          currentPrice: usd("20.00"),
          addPrice: usd("20.00"),
          selected: true,
          maxPurchasable: "10",
        },
        actions: [
          { type: "CHANGE_LINE_ATTRS", fixedParams: { lineKey: "101" }, inputParams: {}, enabled: true },
          { type: "REMOVE", fixedParams: { lineKey: "101" }, inputParams: {}, enabled: true },
        ],
      },
      summary: {
        id: "summary",
        type: "summary",
        data: { selectedCount: 1, itemAmount: usd("20.00"), estimatedSubtotal: usd("20.00"), saved: usd("0.00"), checkoutEnabled: true },
        actions: [],
      },
    },
    hierarchy: { root: "page", children: { page: ["shop:1", "summary"], "shop:1": ["line:101"] } },
    messages: [],
  };
}

async function noHorizontalOverflow(page: Page) {
  const overflow = await page.evaluate(() => document.documentElement.scrollWidth - document.documentElement.clientWidth);
  expect(overflow, "页面不能横向溢出").toBeLessThanOrEqual(0);
}

test("缺必选属性的购物车行：提示、补选、保存后恢复", async ({ page }) => {
  let posted: { actions?: Array<Record<string, unknown>> } | undefined;
  await page.route("**/api/buyer/v1/cart", (r) => r.fulfill({ json: cart(["plat.packing_slip"], {}) }));
  await page.route("**/api/buyer/v1/cart/actions", async (r) => {
    posted = r.request().postDataJSON();
    await r.fulfill({ json: { ...cart([], { "plat.packing_slip": "GIFT" }), version: 4, requestSeq: 1 } });
  });
  await page.route("**/api/buyer/v1/auth/session", (r) => r.fulfill({ status: 401, json: { code: "AUTH_REQUIRED" } }));

  await page.goto("/cart");
  await expect(page.getByText("Please select options")).toBeVisible();
  const select = page.getByRole("combobox", { name: /Packing slip$/ });
  const save = page.getByRole("button", { name: "Save options" });
  await expect(save).toBeDisabled();
  await noHorizontalOverflow(page);
  const width = page.viewportSize()!.width;
  const box = (await select.boundingBox())!;
  expect(box.x + box.width, "选择框在视口内").toBeLessThanOrEqual(width);

  await select.selectOption("GIFT");
  await save.click();
  await expect(page.getByText("Please select options")).toHaveCount(0);
  await expect(page.getByRole("button", { name: "Edit options" })).toBeVisible();
  expect(posted?.actions?.[0]).toMatchObject({ type: "CHANGE_LINE_ATTRS", lineKey: "101", extAttrs: { "plat.packing_slip": "GIFT" } });
  await noHorizontalOverflow(page);
});

test("结算页行内补选：编辑器展开时不横向溢出，选择框在视口内", async ({ page }) => {
  const session = checkoutPage({}, false);
  const line = session.components!["line:L1"];
  line.data = {
    ...line.data,
    payAmount: usd("194.48"),
    unresolvedAttrs: ["plat.packing_slip"],
    attrOptions: [
      {
        code: "plat.packing_slip",
        label: "Packing slip",
        required: true,
        values: [
          { value: "STANDARD", label: "Standard packing slip" },
          { value: "GIFT", label: "Gift packing slip (no prices)" },
        ],
      },
    ],
  };
  line.actions = [...(line.actions ?? []), { type: "CHANGE_LINE_ATTRS", fixedParams: { lineKey: "L1" }, inputParams: {}, enabled: true }];
  await page.route("**/api/buyer/v1/**", (r) => {
    const path = new URL(r.request().url()).pathname;
    if (path.endsWith("/auth/session")) return r.fulfill({ json: { userId: "9", displayName: "Ann" } });
    if (path.includes("/checkout/sessions/")) return r.fulfill({ json: session });
    if (path.endsWith("/addresses")) return r.fulfill({ json: [] });
    return r.fulfill({ status: 404, json: { code: "COMMON_NOT_FOUND" } });
  });
  await page.goto("/checkout?sid=sid-1");
  const select = page.getByRole("combobox", { name: /Packing slip$/ });
  await expect(select).toBeVisible();
  await noHorizontalOverflow(page);
  const box = (await select.boundingBox())!;
  expect(box.x + box.width, "选择框在视口内").toBeLessThanOrEqual(page.viewportSize()!.width);
});

test("真实后端：商品页必选、运营撤值后购物车补选、结算页补选，下单带上属性", async ({ page }) => {
  test.skip(!BACKEND || !MAILPIT || !process.env.E2E_BASE_URL || !CHANNELS_READY, "需要真实后端与本地模拟渠道（同 aftersale.spec）");
  test.setTimeout(180_000);
  const api = await adminContext();
  const shop = await seedShop(api);
  try {
    const slip = "plat.packing_slip";
    const options = (values: string[]) =>
      call(api, "PUT", `/api/admin/v1/tags/offers/${shop.offerId}/attr-options`, { options: [{ code: slip, values, required: true }] });
    await options(["STANDARD", "GIFT"]);

    await page.goto("/");
    await page.getByRole("button", { name: "Reject non-essential" }).click();
    await buyerLogin(page, `e2e.attrs.${randomUUID().slice(0, 8)}@example.test`);
    await addAddress(page);
    const family = await buyerGet(page, `/api/buyer/v1/product-families/${shop.familyId}`);
    const main = page.locator("#main");

    // 商品页：没选不能加购，选了能加购
    const pdpSelect = main.getByRole("combobox", { name: "Packing slip" });
    await expect(async () => {
      await page.goto(family.canonicalUrl);
      await expect(pdpSelect).toBeVisible({ timeout: 3_000 });
    }).toPass({ timeout: 90_000, intervals: [3_000] });
    const add = main.getByRole("button", { name: "Add to cart" });
    await expect(add).toBeDisabled();
    await pdpSelect.selectOption("GIFT");
    await expect(add).toBeEnabled();
    await add.click();
    await expect(main.getByRole("status").filter({ hasText: "Added to your cart." })).toBeVisible();

    // 运营撤下已选的值：购物车提示，补选后恢复
    await options(["STANDARD"]);
    await page.goto("/cart");
    await expect(page.getByText("Please select options")).toBeVisible();
    await noHorizontalOverflow(page);
    await page.getByRole("combobox", { name: /Packing slip$/ }).selectOption("STANDARD");
    await page.getByRole("button", { name: "Save options" }).click();
    await expect(page.getByText("Please select options")).toHaveCount(0);
    await expect(page.getByRole("button", { name: "Edit options" })).toBeVisible();

    // 再撤一次，这次到结算页才补选：提示、不能付款，补选后可付款
    await options(["GIFT"]);
    await page.reload();
    await expect(page.getByText("Please select options")).toBeVisible();
    await page.getByRole("button", { name: "Check out" }).click();
    await expect(page).toHaveURL(/\/checkout\?sid=/);
    await expect(page.getByText("Please select options")).toBeVisible();
    await noHorizontalOverflow(page);
    const sid = new URL(page.url()).searchParams.get("sid")!;
    expect((await buyerGet(page, `/api/buyer/v1/checkout/sessions/${sid}`)).components.submitBar.data.submittable).toBe(false);
    await page.getByRole("combobox", { name: /Packing slip$/ }).selectOption("GIFT");
    await page.getByRole("button", { name: "Save options" }).click();
    await expect(page.getByText("Please select options")).toHaveCount(0);

    // 用页面补选后的会话下单（卡支付走 stripe-mock，页面的 Payment Element 不连外网，同 aftersale.spec 经接口提交）：订单行带上属性
    const session = await buyerGet(page, `/api/buyer/v1/checkout/sessions/${sid}`);
    expect(session.components.submitBar.data.submittable).toBe(true);
    const pay = session.components.summary.data.payAmount;
    const submitted = await buyerPost(page, `/api/buyer/v1/checkout/sessions/${sid}/submit`, {
      expectVersion: session.version,
      submitToken: session.components.submitBar.data.submitToken,
      expectedPayAmount: pay,
      paymentMethod: { methodType: "CARD", confirmationRef: `ctoken_e2e_${randomUUID().slice(0, 8)}` },
    });
    await paySucceeded(process.env.E2E_BASE_URL!, submitted.parentOrderNo, pay.amount);
    const orderNo = submitted.orderNos[0] as string;
    await expect.poll(async () => (await buyerGet(page, `/api/buyer/v1/orders/${orderNo}`)).status, { timeout: 30_000 }).toBe("WAIT_SHIP");
    expect((await buyerGet(page, `/api/buyer/v1/orders/${orderNo}`)).lines[0].extAttrs).toEqual({ [slip]: "GIFT" });
    await page.goto(`/orders/${orderNo}`);
    await expect(page.getByRole("region", { name: "Items" })).toContainText("Packing slip: Gift");
  } finally {
    await teardownShop(api, shop);
    await api.dispose();
  }
});
