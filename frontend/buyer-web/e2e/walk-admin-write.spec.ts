import { randomUUID } from "node:crypto";
import { existsSync } from "node:fs";
import { expect, test, type APIRequestContext, type Browser, type BrowserContext, type Page } from "@playwright/test";
import { adminContext, ADMIN_STATE, BACKEND, call, priceChange, PRODUCT_IMAGE } from "./support/admin";
import { addAddress, buyerGet, buyerLogin, buyerPost, MAILPIT } from "./support/buyer";
import { advanceTracking, CHANNELS_READY, clearPayRiskCounters, paySucceeded } from "./support/channels";
import { retireServiceProvider, seedServiceProvider, seedShop, teardownShop, type SeededShop } from "./support/seed";
import { createStaff, disableStaff, type Staff } from "./support/staff";

/**
 * 管理后台写操作走查（功能收尾 E，变更 iteration-5 #414）：真实后端，真实点页面，断言写入结果（接口或买家端），不只看页面能打开。
 * 只跑 desktop，组内按顺序在一个 worker 里跑（用例共用一份种子与买家；fullyParallel 由 describe.configure 关掉）；数据带随机后缀，全局配置（参数、开关、物流、队列、规则库）结束时恢复。
 * 技能包只暂存，不发布（发布不可逆）。
 *
 * 环境：同 aftersale.spec（E2E_BACKEND_URL、E2E_ADMIN_PASSWORD、E2E_BASE_URL、E2E_MAILPIT_URL、E2E_STRIPE_WEBHOOK_SECRET、
 * E2E_EASYPOST_MOCK_URL、E2E_COMPOSE_PROJECT），另加 E2E_PAYPAL_MOCK_URL（线下退款用，dev http://localhost:12113）。
 * 第二名员工走接口建号（support/staff.ts），本文件不在页面输入任何密码；trace 关闭。
 * stripe-mock 下每次卡支付都记一次付款失败，全量连跑时累积到 PayPal 单被风控拒绝：global-setup 清一次，线下退款用例提交前再清一次（同一轮内也会累积，变更 iteration-5 #455）。
 */
const ADMIN_URL = process.env.E2E_ADMIN_URL ?? BACKEND;
const BUYER_URL = process.env.E2E_BASE_URL;
const PAYPAL_MOCK = process.env.E2E_PAYPAL_MOCK_URL;
const PNG = Buffer.from(
  "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mNk+M/wHwAEAQH/7yMK/gAAAABJRU5ErkJggg==",
  "base64",
);

test.use({ trace: "off", actionTimeout: 15_000, screenshot: "only-on-failure" });

test.describe("管理后台写操作", () => {
  test.skip(
    !BACKEND || !MAILPIT || !BUYER_URL || !CHANNELS_READY,
    "需要真实后端与本地模拟渠道：E2E_BACKEND_URL、E2E_ADMIN_PASSWORD、E2E_BASE_URL、E2E_MAILPIT_URL、E2E_STRIPE_WEBHOOK_SECRET、E2E_EASYPOST_MOCK_URL、E2E_COMPOSE_PROJECT",
  );
  test.skip(({ isMobile }) => isMobile, "管理后台只走桌面");
  test.describe.configure({ mode: "default" });
  test.use({ baseURL: ADMIN_URL, viewport: { width: 1440, height: 900 }, storageState: ADMIN_STATE });

  let api: APIRequestContext;
  let seeded: SeededShop | undefined;
  let staff: Staff | undefined;

  test.beforeAll(async () => {
    api = await adminContext();
  });

  test.afterAll(async () => {
    if (staff) await disableStaff(api, staff);
    if (api) await teardownShop(api, seeded);
    await buyerShared?.ctx.close();
    await api?.dispose();
  });

  const shop = async () => (seeded ??= await seedShop(api));
  const reviewer = async () => (staff ??= await createStaff(api));

  // ---------------------------------------------------------------- 页面工具

  const toast = (page: Page, text: string | RegExp) => expect(page.locator(".ant-message").getByText(text).first()).toBeVisible({ timeout: 15_000 });
  /** 下拉选项是虚拟列表：有搜索框的先输入，再点 .ant-select-item-option。 */
  async function pick(page: Page, label: string, option: string | RegExp) {
    await page.getByRole("combobox", { name: label, exact: true }).click();
    await page.locator(".ant-select-dropdown:visible .ant-select-item-option").filter({ hasText: option }).first().click();
  }
  /** 气泡确认框（Popconfirm）的确定。 */
  const popOk = (page: Page) => page.locator(".ant-popover:visible .ant-popconfirm-buttons .ant-btn-primary").click();
  const confirmOk = (page: Page) => page.locator(".ant-modal-confirm-btns .ant-btn-primary").click();
  const button = (text: string) => new RegExp(`^${text.split("").join("\\s?")}$`);

  /**
   * 共用一个买家：发验证码按 IP 每小时限频（20 次），用例失败时 worker 会重启，所以会话存到 .e2e-auth 复用，反复运行不消耗验证码。
   */
  const BUYER_STATE = ".e2e-auth/write-buyer.json";
  let buyerShared: { ctx: BrowserContext; page: Page } | undefined;
  async function buyerSession(browser: Browser) {
    if (buyerShared) return buyerShared;
    const saved = existsSync(BUYER_STATE) ? BUYER_STATE : { cookies: [], origins: [] };
    let ctx = await browser.newContext({ baseURL: BUYER_URL, storageState: saved });
    let page = await ctx.newPage();
    if (!(await page.request.get("/api/buyer/v1/auth/session")).ok()) {
      await ctx.close();
      ctx = await browser.newContext({ baseURL: BUYER_URL, storageState: { cookies: [], origins: [] } });
      page = await ctx.newPage();
      await buyerLogin(page, `e2e.write.${randomUUID().slice(0, 8)}@example.test`);
      await addAddress(page);
      await ctx.storageState({ path: BUYER_STATE });
    }
    buyerShared = { ctx, page };
    return buyerShared;
  }

  /** 新买家（种子商品每人限购 3 件；隐私请求按账号每小时限频），用完关掉。 */
  async function freshBuyer(browser: Browser, prefix: string) {
    const ctx = await browser.newContext({ baseURL: BUYER_URL, storageState: { cookies: [], origins: [] } });
    const page = await ctx.newPage();
    await buyerLogin(page, `e2e.${prefix}.${randomUUID().slice(0, 8)}@example.test`);
    await addAddress(page);
    return { ctx, page };
  }

  async function checkoutSession(buyer: Page, offerId: string, serviceOfferIds: string[] = []) {
    await buyerPost(buyer, "/api/buyer/v1/cart/items", { offerId, quantity: "1", ...(serviceOfferIds.length ? { serviceOfferIds } : {}) });
    const cart = await buyerGet(buyer, "/api/buyer/v1/cart");
    const ids = Object.values(cart.components as Record<string, { type: string; data: { cartItemId: string; offerId: string } }>)
      .filter((c) => c.type === "line" && c.data.offerId === offerId)
      .map((c) => c.data.cartItemId);
    return buyerPost(buyer, "/api/buyer/v1/checkout/sessions", { source: "FROM_CART", cartItemIds: ids });
  }

  /** 卡支付：stripe-mock + 自签 payment_intent.succeeded，返回子单号（同 aftersale.spec）。 */
  async function submitCard(buyer: Page, session: { sid: string; version: number; components: Record<string, { data: Record<string, never> }> }) {
    const pay = session.components.summary.data.payAmount as unknown as { amount: string; currency: string };
    const submitted = await buyerPost(buyer, `/api/buyer/v1/checkout/sessions/${session.sid}/submit`, {
      expectVersion: session.version,
      submitToken: session.components.submitBar.data.submitToken,
      expectedPayAmount: pay,
      paymentMethod: { methodType: "CARD", confirmationRef: `ctoken_e2e_${randomUUID().slice(0, 8)}` },
    });
    await paySucceeded(BUYER_URL!, submitted.parentOrderNo, pay.amount);
    const orderNo = submitted.orderNos[0] as string;
    await expect.poll(async () => (await buyerGet(buyer, `/api/buyer/v1/orders/${orderNo}`)).status, { timeout: 30_000 }).toBe("WAIT_SHIP");
    return orderNo;
  }

  async function shipAndDeliver(buyer: Page, orderNo: string) {
    let deliveryNo: string | undefined;
    await expect
      .poll(async () => {
        deliveryNo = (await call(api, "GET", `/api/admin/v1/fulfillment/deliveries?tab=ALL&keyword=${orderNo}`)).items?.[0]?.deliveryNo;
        return deliveryNo;
      })
      .toBeTruthy();
    const outcomes = await call(api, "POST", "/api/admin/v1/fulfillment/labels/batch", { deliveryNos: [deliveryNo] });
    expect(outcomes[0].success, JSON.stringify(outcomes[0])).toBeTruthy();
    const packages = (await call(api, "GET", `/api/admin/v1/fulfillment/orders/${orderNo}/packages`)) as Array<{ direction: string; trackingNo?: string }>;
    const trackingNo = packages.find((x) => x.direction === "OUTBOUND" && x.trackingNo)!.trackingNo!;
    await call(api, "POST", "/api/admin/v1/fulfillment/outbound/scan", { trackingNo });
    expect(await advanceTracking(trackingNo, "in_transit")).toBe(200);
    expect(await advanceTracking(trackingNo, "delivered")).toBe(200);
    await expect.poll(async () => (await buyerGet(buyer, `/api/buyer/v1/orders/${orderNo}`)).status, { timeout: 30_000 }).toBe("SHIPPED");
  }

  // ---------------------------------------------------------------- 商品与价格

  test("商品：新建 offer、过审、设价、入库后上架，买家可见", async ({ page }) => {
    test.setTimeout(120_000);
    const s = await shop();
    const tag = randomUUID().slice(0, 8).toUpperCase();
    const product = await call(api, "GET", `/api/admin/v1/offers/${s.offerId}`);
    const source = await call(api, "GET", `/api/admin/v1/product-library/products/${product.productId}`);
    const familyId = (await call(api, "POST", "/api/admin/v1/product-library/families", { categoryId: source.categoryId, brandId: source.brandId, name: `Write Fan ${tag}`, variantAttrIds: [] })).id;
    const model = `WRITE-${tag}`;
    await call(api, "POST", "/api/admin/v1/product-library/products", {
      requestId: `write-${tag}`,
      familyId,
      type: "GOODS",
      modelNumber: model,
      title: `Write Fan ${tag}`,
      variantAttrs: [],
      attrs: [],
      weightLb: 2,
      mainImage: PRODUCT_IMAGE,
    });

    await page.goto("/offers");
    await page.getByRole("button", { name: "新建商品" }).click();
    await page.getByLabel("关键词").fill(model);
    await page.getByRole("button", { name: "匹配产品库" }).click();
    await page.getByRole("button", { name: button("选择") }).click();
    await page.getByLabel("商家 SKU").fill(model);
    await page.getByRole("button", { name: button("创建") }).click();
    await toast(page, "已创建");

    let offerId = "";
    await expect
      .poll(async () => {
        offerId = (await call(api, "GET", `/api/admin/v1/offers?keyword=${model}`)).items?.[0]?.offerId ?? "";
        return offerId;
      })
      .toBeTruthy();
    expect((await call(api, "GET", `/api/admin/v1/offers/${offerId}`)).status).toBe("DRAFT");
    await expect.poll(async () => (await call(api, "GET", `/api/admin/v1/inventory/stocks?keyword=${offerId}`)).items.length, { timeout: 30_000 }).toBeGreaterThan(0);
    const warehouseId = (await call(api, "GET", `/api/admin/v1/inventory/stocks?keyword=${offerId}`)).items[0].warehouseId;
    await call(api, "POST", `/api/admin/v1/product-reviews/offers/${offerId}/content-review`, { approve: true });
    await call(api, "POST", "/api/admin/v1/prices/changes", priceChange(offerId, "39.00"));
    const no = (await call(api, "POST", "/api/admin/v1/inventory/adjustments", { requestId: randomUUID(), warehouseId, type: "INBOUND", supplierName: "E2E", lines: [{ offerId, quantity: "5", unitCost: "9.00" }] })).adjustmentNo;
    await call(api, "POST", `/api/admin/v1/inventory/adjustments/${no}/confirm`);

    await page.reload();
    await page.getByLabel("搜索商品").fill(model);
    await page.getByLabel("搜索商品").press("Enter");
    const row = page.getByRole("row").filter({ hasText: model });
    await row.getByRole("button", { name: button("上架") }).click();
    await expect.poll(async () => (await call(api, "GET", `/api/admin/v1/offers/${offerId}`)).status, { timeout: 15_000 }).toBe("ON_SHELF");
    const res = await fetch(`${BUYER_URL}/api/buyer/v1/product-families/${familyId}`);
    expect(res.status).toBe(200);
  });

  test("价格：页面改标准售价后立即生效", async ({ page }) => {
    const s = await shop();
    await page.goto("/prices");
    await page.getByLabel("商品 ID", { exact: true }).fill(s.offerId);
    await page.getByRole("button", { name: button("查询") }).click();
    await page.getByLabel("标准售价").last().fill("189.00");
    await page.getByLabel("原因").fill("e2e write walk");
    await page.getByRole("button", { name: button("改价") }).click();
    await toast(page, /已生效|已提交/);
    await expect(page.getByText("$189.00").first()).toBeVisible();
    // 买家接口同步看到新价（详情 no-cache）
    await expect.poll(async () => JSON.stringify(await (await fetch(`${BUYER_URL}/api/buyer/v1/product-families/${s.familyId}`)).json()), { timeout: 15_000 }).toContain("189.00");
    await call(api, "POST", "/api/admin/v1/prices/changes", priceChange(s.offerId, "199.00"));
  });

  // ---------------------------------------------------------------- 营销

  test("促销：页面创建满减并上线，结束后恢复", async ({ page }) => {
    const tag = randomUUID().slice(0, 8);
    const name = `Write Promo ${tag}`;
    await page.goto("/promotion");
    await page.getByRole("button", { name: "新建活动" }).click();
    const modal = page.getByRole("dialog");
    await modal.getByLabel("名称").fill(name);
    await modal.getByLabel("门槛1").fill("9000.00");
    await modal.getByLabel("优惠1").fill("1.00");
    // 适用范围缺省“全场通用”，选“指定商品或类目”后才出现圈品项（cn-#139）
    await modal.getByText("指定商品或类目").click();
    // 按标签圈品收在折叠的“高级”里；可多选输入框，回车确认一个标签
    await modal.getByText("高级：按标签圈品").click();
    await modal.getByLabel("圈品标签").fill("plat.e2e_none");
    await modal.getByLabel("圈品标签").press("Enter");
    await modal.getByLabel("开始时间").fill(new Date(Date.now() - 60_000).toISOString().slice(0, 16));
    await modal.getByLabel("预算").fill("100.00");
    await modal.getByRole("button", { name: /确\s?定|OK/ }).click();
    await toast(page, "已保存");
    const row = page.getByRole("row").filter({ hasText: name });
    await row.getByRole("button", { name: button("上线") }).click();
    await confirmOk(page);
    await expect(row.getByRole("button", { name: button("暂停") })).toBeVisible();
    await row.getByRole("button", { name: button("结束") }).click();
    await confirmOk(page);
    await expect(row.getByRole("button", { name: button("暂停") })).toHaveCount(0);
  });

  test("券模板：页面创建并上线；CSV 发券后买家收到", async ({ page, browser }) => {
    test.setTimeout(120_000);
    const b = await buyerSession(browser);
    const buyerId = (await buyerGet(b.page, "/api/buyer/v1/auth/session")).userId as string;
    const tag = randomUUID().slice(0, 8);
    const name = `Write Coupon ${tag}`;
    await page.goto("/promotion");
    await page.getByRole("tab", { name: "券模板与发券" }).click();
    await page.getByRole("button", { name: /新建/ }).last().click();
    const modal = page.getByRole("dialog");
    await modal.getByLabel("券名称").fill(name);
    await modal.getByLabel("面额").fill("3.00");
    await modal.getByLabel("天数").fill("30");
    await modal.getByLabel("每人限领").fill("1");
    await modal.getByLabel("券预算").fill("100.00");
    await pick(page, "发放方式", /发放|ISSUE|定向/);
    await modal.getByRole("button", { name: /确\s?定|OK/ }).click();
    await toast(page, "已保存");
    const row = page.getByRole("row").filter({ hasText: name });
    await row.getByRole("button", { name: button("上线") }).click();
    await confirmOk(page);
    await expect(row.getByRole("button", { name: button("暂停") })).toBeVisible();

    await row.getByRole("button", { name: button("发券") }).click();
    const issue = page.getByRole("dialog", { name: /发券/ });
    await issue.getByRole("radio", { name: "上传 CSV" }).check();
    await issue.getByLabel("名单文件").setInputFiles({ name: "buyers.csv", mimeType: "text/csv", buffer: Buffer.from(`buyerId\n${buyerId}\n`) });
    await issue.getByRole("button", { name: /确\s?定|OK/ }).click();
    await toast(page, /已发放|已提交批次/);
    await expect
      .poll(async () => JSON.stringify(await buyerGet(b.page, "/api/buyer/v1/coupons?tab=AVAILABLE&page=1")), { timeout: 60_000 })
      .toContain(name);
    // 收尾：没有圈品范围的测试券不留在线
    await row.getByRole("button", { name: button("结束") }).click();
    await confirmOk(page);
    await expect(row.getByRole("button", { name: button("暂停") })).toHaveCount(0);
  });

  // ---------------------------------------------------------------- 订单与售后

  test("订单：备注写入，导出 CSV 含该单", async ({ page, browser }) => {
    test.setTimeout(120_000);
    const s = await shop();
    const b = await buyerSession(browser);
    const orderNo = await submitCard(b.page, await checkoutSession(b.page, s.offerId));
    await page.goto("/orders");
    await page.getByLabel("订单号", { exact: true }).fill(orderNo);
    await page.getByRole("button", { name: button("查询") }).click();
    await page.getByRole("button", { name: orderNo }).click();
    const note = `check with warehouse ${randomUUID().slice(0, 6)}`;
    await page.getByRole("tab", { name: "内部备注" }).click();
    await page.getByLabel("新备注").fill(note);
    await page.getByRole("button", { name: button("添加") }).click();
    await expect(page.getByText(note)).toBeVisible();
    // 打开的订单记在地址里，刷新后抽屉仍开着、挡住列表：重新进列表页
    await page.goto("/orders");
    await page.getByLabel("订单号", { exact: true }).fill(orderNo);
    await page.getByRole("button", { name: button("查询") }).click();
    const [download] = await Promise.all([page.waitForEvent("download"), page.getByRole("link", { name: "导出 CSV" }).click()]);
    const stream = await download.createReadStream();
    const chunks: Buffer[] = [];
    for await (const c of stream) chunks.push(c as Buffer);
    expect(Buffer.concat(chunks).toString("utf8")).toContain(orderNo);
  });

  test("售后：代客建单 → 页面同意 → 退款到账", async ({ page, browser }) => {
    test.setTimeout(180_000);
    const s = await shop();
    const b = await buyerSession(browser);
    const orderNo = await submitCard(b.page, await checkoutSession(b.page, s.offerId));
    await shipAndDeliver(b.page, orderNo);
    const detail = await buyerGet(b.page, `/api/buyer/v1/orders/${orderNo}`);
    const itemId = (detail.items ?? detail.lines)[0].itemId as string;
    const created = await call(api, "POST", "/api/admin/v1/aftersales/on-behalf", {
      orderNo,
      type: "REFUND_ONLY_SHIPPED",
      items: [{ itemId, quantity: "1" }],
      reasonCode: "OTHER",
      description: "e2e goodwill",
    });
    expect(created.status).toBe("WAIT_SELLER_AUDIT");
    const no = created.aftersaleNo as string;
    await page.goto("/aftersales");
    await page.getByLabel("售后单号或订单号").fill(no);
    await page.getByLabel("售后单号或订单号").press("Enter");
    await page.getByRole("button", { name: no }).click();
    await page.getByRole("button", { name: button("同意") }).click();
    await page.getByRole("button", { name: button("试算") }).click();
    await expect(page.getByText("退款总额").last()).toBeVisible();
    await page.getByRole("button", { name: "确认同意" }).click();
    await expect.poll(async () => (await call(api, "GET", `/api/admin/v1/aftersales/${no}`)).summary.status, { timeout: 60_000 }).toBe("REFUNDED");
  });

  test("线下退款：渠道失败 → 登记 → 登记人不能复核 → 另一人复核通过", async ({ page, browser }) => {
    test.skip(!PAYPAL_MOCK, "需要 E2E_PAYPAL_MOCK_URL（paypal-mock 才能让退款失败）");
    test.setTimeout(180_000);
    const s = await shop();
    const b = await buyerSession(browser);
    // 同一轮前面的卡支付已累积失败计数；只清 pay:fail / pay:block，不影响别的用例的业务数据
    clearPayRiskCounters();
    const session = await checkoutSession(b.page, s.offerId);
    const token = session.components.submitBar.data.submitToken;
    const pay = session.components.summary.data.payAmount;
    const pp = await buyerPost(b.page, `/api/buyer/v1/checkout/sessions/${session.sid}/paypal-order`, { submitToken: token });
    expect((await fetch(`${PAYPAL_MOCK}/_mock/orders/${pp.orderId}/approve`, { method: "POST" })).ok).toBeTruthy();
    const submitted = await buyerPost(b.page, `/api/buyer/v1/checkout/sessions/${session.sid}/submit`, {
      expectVersion: session.version,
      submitToken: token,
      expectedPayAmount: pay,
      paymentMethod: { methodType: "PAYPAL", confirmationRef: pp.orderId },
    });
    expect(submitted.paymentStatus, JSON.stringify(submitted)).toBe("SUCCEEDED");
    const orderNo = submitted.orderNos[0] as string;
    await expect.poll(async () => (await buyerGet(b.page, `/api/buyer/v1/orders/${orderNo}`)).status, { timeout: 60_000 }).toBe("WAIT_SHIP");
    const detail = await buyerGet(b.page, `/api/buyer/v1/orders/${orderNo}`);
    const itemId = (detail.items ?? detail.lines)[0].itemId as string;
    expect((await fetch(`${PAYPAL_MOCK}/_mock/refunds/next?status=FAILED`, { method: "POST" })).ok).toBeTruthy();
    const afs = await call(api, "POST", "/api/admin/v1/aftersales/seller-refunds", { orderNo, items: [{ itemId, quantity: "1" }], reasonCode: "OUT_OF_STOCK", description: "e2e" });
    let refundNo = "";
    await expect
      .poll(
        async () => {
          const rows = (await call(api, "GET", `/api/admin/v1/payment/refunds?keyword=${afs.aftersaleNo}`)).items as Array<{ refundNo: string; status: string }>;
          refundNo = rows[0]?.refundNo ?? "";
          return rows[0]?.status;
        },
        { timeout: 60_000 },
      )
      .toBe("FAILED");

    await page.goto("/payment/ops");
    await page.getByLabel("退款关键字").fill(refundNo);
    await page.getByLabel("退款关键字").press("Enter");
    await page.getByRole("button", { name: refundNo }).click();
    await page.getByRole("button", { name: "登记线下退款" }).click();
    await pick(page, "线下方式", /支票/);
    await page.getByLabel("支票号 / 转账流水号").fill(`CHK-${randomUUID().slice(0, 6)}`);
    await page.getByLabel("说明").last().fill("e2e offline");
    await page.getByRole("button", { name: button("登记") }).click();
    await toast(page, "已登记，等待复核");

    // 登记人复核被拒
    await page.getByRole("button", { name: "复核通过" }).click();
    await expect(page.locator(".ant-message")).toContainText(/.+/);
    expect((await call(api, "GET", `/api/admin/v1/payment/refunds/${refundNo}`)).refund.status).toBe("OFFLINE_PENDING");

    const second = await reviewer();
    const ctx2 = await browser.newContext({ baseURL: ADMIN_URL, storageState: second.state, viewport: { width: 1440, height: 900 } });
    const p2 = await ctx2.newPage();
    await p2.goto("/payment/ops");
    await p2.getByLabel("退款关键字").fill(refundNo);
    await p2.getByLabel("退款关键字").press("Enter");
    await p2.getByRole("button", { name: refundNo }).click();
    await p2.getByRole("button", { name: "复核通过" }).click();
    await toast(p2, "已复核通过");
    await expect.poll(async () => (await call(api, "GET", `/api/admin/v1/payment/refunds/${refundNo}`)).refund.status, { timeout: 15_000 }).toBe("OFFLINE_DONE");
    await ctx2.close();
  });

  // ---------------------------------------------------------------- 履约

  /** 服务券商品（同 virtual-review.spec）。 */
  async function seedVirtual(type: "VOUCHER" | "CREDENTIAL") {
    const tag = randomUUID().slice(0, 8);
    const storeName = `Write Wash ${tag}`;
    const store = (await call(api, "POST", "/api/admin/v1/merchant/stores", { name: storeName, address: "500 Broadway", city: "Oakland", state: "CA", zip: "94607", timezone: "America/Los_Angeles" })).id as string;
    const root = (await call(api, "POST", "/api/admin/v1/catalog/categories", { name: `Write Services ${tag}` })).id;
    const leaf = (await call(api, "POST", "/api/admin/v1/catalog/categories", { parentId: root, name: "Car wash", taxCode: "txcd_20030000" })).id;
    const brand = (await call(api, "POST", "/api/admin/v1/catalog/brands", { name: `Washbrand ${tag}` })).id;
    const title = `Write ${type} ${tag}`;
    const familyId = (await call(api, "POST", "/api/admin/v1/product-library/families", { categoryId: leaf, brandId: brand, name: title, variantAttrIds: [] })).id as string;
    const productId = (await call(api, "POST", "/api/admin/v1/product-library/products", { requestId: `write-${tag}`, familyId, type: "VIRTUAL", modelNumber: `W-${tag}`, title, variantAttrs: [], attrs: [], mainImage: "http://localhost:9100/shop-media/product/e2e-wash.jpg" })).productId as string;
    const offerId = (
      await call(api, "POST", "/api/admin/v1/offers", {
        sellerSku: `W-${tag}`,
        productId,
        fulfillmentType: type,
        fulfillmentConfig:
          type === "VOUCHER"
            ? { totalUses: 2, validDays: 30, storeIds: [store], maxUsesPerRedemption: 1, refundPolicy: "EXPIRE_AUTO_REFUND" }
            : { revealRequiresVerification: false, refundPolicy: "UNVIEWED_REFUNDABLE" },
        returnPolicy: { returnable: false, returnDays: 0, buyerPaysReturnShipping: false, policyVersion: "v1" },
        publishIntent: true,
      })
    ).offerId as string;
    return { offerId, title, storeName, tag };
  }

  test("核销台：查券、核销、撤销", async ({ page, browser }) => {
    test.setTimeout(180_000);
    const v = await seedVirtual("VOUCHER");
    await call(api, "POST", `/api/admin/v1/product-reviews/offers/${v.offerId}/content-review`, { approve: true });
    await call(api, "POST", "/api/admin/v1/prices/changes", priceChange(v.offerId, "40.00"));
    await expect.poll(async () => (await call(api, "GET", `/api/admin/v1/offers/${v.offerId}`)).status, { timeout: 20_000 }).toBe("ON_SHELF");
    const b = await buyerSession(browser);
    const session = await checkoutSession(b.page, v.offerId);
    const pay = session.components.summary.data.payAmount;
    const submitted = await buyerPost(b.page, `/api/buyer/v1/checkout/sessions/${session.sid}/submit`, {
      expectVersion: session.version,
      submitToken: session.components.submitBar.data.submitToken,
      expectedPayAmount: pay,
      paymentMethod: { methodType: "CARD", confirmationRef: `ctoken_e2e_${randomUUID().slice(0, 8)}` },
    });
    await paySucceeded(BUYER_URL!, submitted.parentOrderNo, pay.amount);
    const orderNo = submitted.orderNos[0] as string;
    let voucherNo = "";
    await expect
      .poll(
        async () => {
          voucherNo = (await buyerGet(b.page, `/api/buyer/v1/orders/${orderNo}/vouchers`))[0]?.voucherNo ?? "";
          return voucherNo;
        },
        { timeout: 30_000 },
      )
      .toBeTruthy();
    const { token } = await buyerPost(b.page, `/api/buyer/v1/vouchers/${voucherNo}/redeem-token`, {});

    await page.goto("/fulfillment/vouchers");
    const store = page.getByRole("combobox", { name: "门店" });
    await store.click();
    await store.fill(v.storeName);
    await page.locator(".ant-select-item-option", { hasText: v.storeName }).click();
    await page.getByLabel("动态核销码").fill(token);
    await page.getByRole("button", { name: /查\s?券/ }).click();
    await expect(page.getByText(voucherNo)).toBeVisible();
    await page.getByRole("button", { name: /确认核销/ }).click();
    await toast(page, /已核销 1 次/);
    await expect.poll(async () => (await buyerGet(b.page, `/api/buyer/v1/vouchers/${voucherNo}`)).voucher.remainingUses, { timeout: 20_000 }).toBe(1);

    const log = page.getByRole("row").filter({ hasText: voucherNo });
    await log.getByRole("button", { name: button("撤销") }).click();
    const confirm = page.locator(".ant-modal-confirm-btns .ant-btn-primary, .ant-popconfirm-buttons .ant-btn-primary");
    if (await confirm.first().isVisible().catch(() => false)) await confirm.first().click();
    await toast(page, "已撤销");
    await expect.poll(async () => (await buyerGet(b.page, `/api/buyer/v1/vouchers/${voucherNo}`)).voucher.remainingUses, { timeout: 20_000 }).toBe(2);
  });

  test("凭证池：导入，同批次重复提交不重复", async ({ page }) => {
    test.setTimeout(90_000);
    const v = await seedVirtual("CREDENTIAL");
    const batch = `B-${v.tag}`;
    const codes = `CODE-${v.tag}-1\nCODE-${v.tag}-2\nCODE-${v.tag}-3`;
    await page.goto("/fulfillment/credentials");
    for (let i = 0; i < 2; i++) {
      await page.getByRole("button", { name: "导入凭证" }).first().click();
      const modal = page.getByRole("dialog", { name: "导入凭证" });
      await modal.getByLabel("商品 ID").fill(v.offerId);
      await modal.getByLabel("批次号").fill(batch);
      await modal.getByLabel("凭证").fill(codes);
      await modal.getByRole("button", { name: button("导入") }).click();
      await expect(modal).toHaveCount(0, { timeout: 15_000 });
    }
    const rows = (await call(api, "GET", "/api/admin/v1/fulfillment/credentials")) as Array<{ offerId: string } & Record<string, number>>;
    const row = rows.find((r) => r.offerId === v.offerId)!;
    expect(row.available ?? row.availableCount).toBe(3);
  });

  test("服务方：页面新建、登记并审核资质、启用", async ({ page }) => {
    const tag = randomUUID().slice(0, 8).toUpperCase();
    const name = `Write Provider ${tag}`;
    await page.goto("/fulfillment/service-providers");
    await page.getByRole("button", { name: /新建服务方/ }).click();
    const form = page.getByRole("dialog");
    await form.getByLabel("编码").fill(`W${tag}`);
    await form.getByLabel("名称").fill(name);
    await form.getByLabel("联系电话").fill("+12015550100");
    await form.getByLabel("联系邮箱").fill("provider@example.test");
    await form.getByRole("button", { name: /保\s?存|确\s?定|OK/ }).click();
    await toast(page, /已创建/);
    const row = page.getByRole("row").filter({ hasText: name });
    await row.getByRole("button", { name: button("管理") }).click();
    const day = (n: number) => new Date(Date.now() + n * 86_400_000).toISOString().slice(0, 10);
    for (const t of ["GENERAL_LIABILITY", "WORKERS_COMP"]) {
      await page.locator(".ant-drawer form .ant-select").first().click();
      await page.locator(".ant-select-dropdown:visible .ant-select-item-option").filter({ hasText: t }).click();
      await page.getByPlaceholder("编号").fill(`${t}-${tag}`);
      await page.getByPlaceholder("生效").fill(day(-1));
      await page.getByPlaceholder("生效").press("Tab"); // 回车会连带提交（表单保留上一次的值）
      await page.getByPlaceholder("到期").fill(day(365));
      await page.getByPlaceholder("到期").press("Enter"); // 选定日期并提交表单
      const lic = page.getByRole("row").filter({ hasText: `${t}-${tag}` });
      await expect(lic).toBeVisible();
      await expect(page.getByPlaceholder("编号"), "登记成功后表单清空").toHaveValue("");
      await lic.getByRole("button", { name: button("通过") }).click();
      await expect(lic.getByRole("button", { name: button("通过") })).toHaveCount(0);
    }
    await page.getByRole("button", { name: "启用 / 恢复" }).click();
    await toast(page, "已启用");
    type Row = { id: string; name: string; status: string };
    const providers = (await call(api, "GET", "/api/admin/v1/service/providers")) as Row[] | { items: Row[] };
    const list = Array.isArray(providers) ? providers : providers.items;
    const created = list.find((p) => p.name === name);
    expect(created?.status).toBe("ACTIVE");
    // 收尾：停用本次新建的服务方，免得它一直参与 dev 的时段合并（#769）
    await retireServiceProvider(api, created?.id);
  });

  test("服务工单：改约、改派、代录完工", async ({ page, browser }) => {
    test.setTimeout(240_000);
    const s = await shop();
    const b = await freshBuyer(browser, "workorder");
    let session = await checkoutSession(b.page, s.offerId, [s.serviceOfferId]);
    const picker = session.components.services.data.slotPickers[0];
    const slot = picker.slots.filter((x: { available?: boolean }) => x.available !== false).at(-1);
    session = await buyerPost(b.page, `/api/buyer/v1/checkout/sessions/${session.sid}/actions`, {
      expectVersion: session.version,
      requestSeq: 1,
      actions: [{ type: "HOLD_SLOT", serviceLineKey: picker.serviceLineKey, slotId: slot.slotId }],
    });
    const orderNo = await submitCard(b.page, session);
    // 第二个服务方（同区域）：改派的目标
    const other = await seedServiceProvider(api, `W${randomUUID().slice(0, 6).toUpperCase()}`, "802");

    await page.goto("/fulfillment/work-orders");
    await page.getByLabel("订单号").fill(orderNo);
    await page.getByLabel("订单号").press("Enter");
    await page.getByRole("tab", { name: "全部" }).click();
    await page.getByRole("button", { name: button("处理") }).first().click();
    const drawer = page.locator(".ant-drawer");
    // 改约：换成另一个时段（下单时选的是最后一个）
    await pick(page, "时段", /AM/);
    await drawer.getByRole("button", { name: "确认时段" }).click();
    await toast(page, "已处理");
    await expect(drawer.getByText(/^0 \/ 1 \/ /)).toBeVisible();
    // 改派
    const providerSelect = page.getByRole("combobox", { name: "服务方" });
    await providerSelect.click();
    await providerSelect.fill(other.name);
    await page.locator(".ant-select-dropdown:visible .ant-select-item-option").filter({ hasText: other.name }).click();
    await drawer.getByRole("button", { name: button("派单") }).click();
    await expect(drawer.getByText(other.name).first()).toBeVisible({ timeout: 15_000 });
    await drawer.getByRole("button", { name: "代录到仓提货" }).click();
    await expect.poll(async () => (await buyerGet(b.page, `/api/buyer/v1/orders/${orderNo}`)).status, { timeout: 60_000 }).toBe("SHIPPED");
    // 代录开工、完工（完工要凭证照片，真实直传 MinIO）
    await pick(page, "结果", /开工/);
    await drawer.getByRole("button", { name: button("提交") }).click();
    await expect(drawer.getByText("开工").first()).toBeVisible({ timeout: 15_000 });
    await pick(page, "结果", /完工/);
    await drawer.getByLabel("凭证照片（完工、现场不具备条件必填）").setInputFiles({ name: "done.png", mimeType: "image/png", buffer: PNG });
    await expect(drawer.getByRole("button", { name: /已上传/ })).toBeVisible({ timeout: 20_000 });
    await drawer.getByRole("button", { name: button("提交") }).click();
    await expect(drawer.locator(".ant-descriptions").getByText(/完工/).first()).toBeVisible({ timeout: 15_000 });
    await b.ctx.close();
    // 改派目标是本用例建的服务方，工单已完工，停用（#769）
    await retireServiceProvider(api, other.id);
  });

  test("物流设置：保存冷静期后恢复", async ({ page }) => {
    const path = "/api/admin/v1/fulfillment/settings";
    const before = await call(api, "GET", path);
    try {
      await page.goto("/fulfillment/settings");
      const next = String(Number(before.coolingMinutes ?? 30) + 1);
      await page.getByRole("spinbutton", { name: "冷静期" }).fill(next);
      await page.getByRole("button", { name: /保\s?存/ }).first().click();
      await toast(page, "已保存");
      expect(String((await call(api, "GET", path)).coolingMinutes)).toBe(next);
    } finally {
      const { version } = await call(api, "GET", path);
      await call(api, "PUT", path, { ...before, version });
    }
    expect((await call(api, "GET", path)).coolingMinutes).toBe(before.coolingMinutes);
  });

  // ---------------------------------------------------------------- 隐私与系统

  test("隐私请求：买家发起 → 延期 → 驳回 / 完成，买家能看到结果", async ({ page, browser }) => {
    test.setTimeout(120_000);
    const b = await freshBuyer(browser, "privacy");
    const req = await buyerPost(b.page, "/api/buyer/v1/privacy/requests", { requestId: randomUUID(), type: "CORRECT" });
    const no = req.requestNo as string;
    await page.goto(`/privacy/requests/${no}`);
    await page.getByRole("button", { name: button("延期") }).click();
    await page.getByLabel("延期天数").fill("30");
    await page.getByLabel(/原因/).fill("Need more time to verify");
    await page.getByRole("button", { name: /确\s?定/ }).click();
    await toast(page, "已延期并通知买家");
    await expect(page.getByText(/已延期|延期/).first()).toBeVisible();
    await page.getByRole("button", { name: button("驳回") }).click();
    await page.getByRole("dialog").getByLabel(/原因/).fill("Could not verify the request");
    await page.getByRole("button", { name: /确\s?定/ }).click();
    await toast(page, "已驳回并通知买家");
    const mine = (await buyerGet(b.page, "/api/buyer/v1/privacy/requests")) as Array<{ requestNo: string; status: string }>;
    expect(mine.find((r) => r.requestNo === no)?.status).toBe("REJECTED");

    // 另一条：人工完成
    const second = (await buyerPost(b.page, "/api/buyer/v1/privacy/requests", { requestId: randomUUID(), type: "CORRECT" })).requestNo as string;
    await page.goto(`/privacy/requests/${second}`);
    // 更正要人工处理：逐个标记模块任务，全部处理后才能完成
    await expect(page.getByRole("button", { name: "标记结果" }).first()).toBeVisible();
    while (await page.getByRole("button", { name: "标记结果" }).count()) {
      const remaining = await page.getByRole("button", { name: "标记结果" }).count();
      await page.getByRole("button", { name: "标记结果" }).first().click();
      await pick(page, "结果", "已完成");
      await page.getByRole("dialog").getByLabel(/内部备注/).fill("Name corrected");
      await page.getByRole("dialog").getByRole("button", { name: /确\s?定/ }).click();
      await expect(page.getByRole("button", { name: "标记结果" })).toHaveCount(remaining - 1);
    }
    const finish = page.getByRole("button", { name: button("完成") });
    if (await finish.isVisible()) {
      await finish.click();
      await page.getByRole("dialog").getByLabel(/完成说明/).fill("Name corrected");
      await page.getByRole("dialog").getByRole("button", { name: /确\s?定/ }).click();
      await toast(page, "已完成");
    }
    const after = (await buyerGet(b.page, "/api/buyer/v1/privacy/requests")) as Array<{ requestNo: string; status: string }>;
    expect(after.find((r) => r.requestNo === second)?.status).toBe("COMPLETED");
    await b.ctx.close();
  });

  test("参数与开关：修改后生效，结束恢复", async ({ page }) => {
    const key = "cs.sla.re-escalate-minutes";
    const list = async () => (await call(api, "GET", "/api/admin/v1/system/configs")) as Array<{ key: string; value: string; version: number }>;
    const before = (await list()).find((c) => c.key === key)!;
    const flagKey = "payment.reconcile.paypal";
    const flags = async () => (await call(api, "GET", "/api/admin/v1/system/feature-flags")) as Array<{ key: string; enabled: boolean; rules?: string; version: number }>;
    const flagBefore = (await flags()).find((f) => f.key === flagKey);
    try {
      await page.goto("/system/config");
      await page.getByRole("tab", { name: "运行参数" }).click();
      await page.getByPlaceholder("按键名或说明搜索").fill(key);
      await page.getByRole("row").filter({ hasText: key }).getByRole("button").first().click();
      await page.getByRole("dialog").getByRole("spinbutton").fill(String(Number(before.value) + 1));
      await page.getByRole("dialog").getByRole("button", { name: /保\s?存/ }).click();
      await confirmOk(page);
      await toast(page, "已修改");
      expect((await list()).find((c) => c.key === key)!.value).toBe(String(Number(before.value) + 1));

      if (flagBefore) {
        await page.getByRole("tab", { name: "功能开关" }).click();
        await page.getByPlaceholder("按键名或说明搜索").fill(flagKey);
        await page.getByRole("switch", { name: `切换 ${flagKey}` }).click();
        await confirmOk(page);
        await expect.poll(async () => (await flags()).find((f) => f.key === flagKey)!.enabled).toBe(!flagBefore.enabled);
      }
    } finally {
      const now = (await list()).find((c) => c.key === key)!;
      if (now.value !== before.value) await call(api, "PUT", `/api/admin/v1/system/configs/${key}`, { value: before.value, version: now.version, reason: "e2e restore" });
      if (flagBefore) {
        const f = (await flags()).find((x) => x.key === flagKey)!;
        if (f.enabled !== flagBefore.enabled) await call(api, "PUT", `/api/admin/v1/system/feature-flags/${flagKey}`, { enabled: flagBefore.enabled, rules: flagBefore.rules, version: f.version, reason: "e2e restore" });
      }
    }
    expect((await list()).find((c) => c.key === key)!.value).toBe(before.value);
  });

  test("搜索同义词：新建后出现在列表，可编辑", async ({ page }) => {
    const tag = randomUUID().slice(0, 8);
    await page.goto("/search-ops");
    await page.getByRole("tab", { name: "同义词" }).click();
    await page.getByRole("button", { name: "新建同义词" }).click();
    await page.getByLabel("等价词").fill(`e2e${tag}, e2ealias${tag}`);
    await page.locator(".ant-drawer").getByRole("button", { name: /保\s?存/ }).click();
    const row = page.getByRole("row").filter({ hasText: `e2e${tag}` });
    await expect(row).toBeVisible();
    await row.getByRole("button").first().click();
    await page.getByLabel("等价词").fill(`e2e${tag}, e2eedit${tag}`);
    await page.locator(".ant-drawer").getByRole("button", { name: /保\s?存/ }).click();
    await expect(page.getByRole("row").filter({ hasText: `e2eedit${tag}` })).toBeVisible();
    // 立即生效：触发重建索引（几分钟，这里只看受理；同义词的搜索效果在 SearchOpsIntegrationTest）
    await page.getByRole("button", { name: "立即生效（重建索引）" }).click();
    await toast(page, /已开始重建索引/);
    // 收尾：下线测试同义词
    const synonyms = (await call(api, "GET", "/api/admin/v1/search/ops/synonyms")) as Array<{ id: string; terms: string; version: number }>;
    const mine = synonyms.find((x) => x.terms.includes(`e2eedit${tag}`))!;
    await call(api, "PUT", `/api/admin/v1/search/ops/synonyms/${mine.id}`, { terms: mine.terms, status: "OFFLINE", version: mine.version });
  });

  test("帮助文章：新建、发布买家可见、下线买家 404", async ({ page }) => {
    test.setTimeout(150_000);
    const slug = `e2e-${randomUUID().slice(0, 8)}`;
    await page.goto("/cms/help");
    await page.getByRole("button", { name: /新建/ }).click();
    const drawer = page.locator(".ant-drawer:visible, .ant-modal:visible").last();
    await drawer.getByLabel(/地址/).fill(slug);
    await drawer.getByLabel(/标题/).fill(`E2E article ${slug}`);
    await drawer.getByLabel(/分组/).fill("E2E");
    await drawer.getByLabel(/正文/).fill("Version one");
    await drawer.getByRole("button", { name: "保存为草稿" }).click();
    await expect(page.getByRole("row").filter({ hasText: slug })).toBeVisible();
    const editor = page.locator(".ant-drawer:visible").last(); // 保存后自动打开编辑抽屉
    await editor.getByRole("button", { name: "发布草稿" }).click();
    await page.getByRole("dialog", { name: "发布草稿" }).getByRole("button", { name: "确认发布" }).click();
    await toast(page, /已发布/);
    await expect.poll(async () => (await fetch(`${BUYER_URL}/api/buyer/v1/help/articles/${slug}`)).status, { timeout: 90_000, intervals: [3_000] }).toBe(200);
    await page.locator(".ant-drawer:visible").last().getByRole("button", { name: button("下线") }).click();
    await toast(page, "已下线");
    await expect.poll(async () => (await fetch(`${BUYER_URL}/api/buyer/v1/help/articles/${slug}`)).status, { timeout: 90_000, intervals: [3_000] }).toBe(404);
  });

  test("通知模板：内容不变地存草稿并发布，版本递增", async ({ page }) => {
    const code = "CASE_SLA_ESCALATED";
    const active = async () =>
      ((await call(api, "GET", "/api/admin/v1/notification/templates")) as Array<{ templateCode: string; channel: string; activeVersion: number }>).find((t) => t.templateCode === code && t.channel === "EMAIL")!.activeVersion;
    const before = await active();
    await page.goto("/notification/templates");
    await page.getByLabel("按模板编码搜索").fill(code);
    await page.getByLabel("按模板编码搜索").press("Enter");
    await page.getByRole("button", { name: `编辑 ${code} EMAIL` }).click();
    const drawer = page.locator(".ant-drawer:visible");
    await drawer.getByRole("button", { name: "保存草稿" }).click();
    await toast(page, "草稿已保存，发布后才会生效");
    await drawer.getByRole("button", { name: button("预览") }).click();
    await expect(page.getByText(/预览/).first()).toBeVisible();
    await page.keyboard.press("Escape");
    await expect(drawer.getByRole("button", { name: "发布草稿" })).toBeEnabled();
    await drawer.getByRole("button", { name: "发布草稿" }).click();
    await confirmOk(page);
    await toast(page, "已发布");
    await expect.poll(active).toBeGreaterThan(before);
  });

  test("定时任务：手动执行并在运行记录看到成功", async ({ page }) => {
    test.setTimeout(120_000);
    const job = "promotion.coupon-expiry";
    await page.goto("/system/jobs");
    await page.getByLabel("按任务名搜索").fill(job); // 列表分页，先按名字筛出来
    await page.getByRole("button", { name: `手动执行 ${job}` }).click();
    await page.getByRole("dialog").getByLabel("原因").fill("e2e write walk");
    await page.getByRole("dialog").getByRole("button", { name: "确认执行" }).click();
    await toast(page, /已登记/);
    await expect
      .poll(
        async () => {
          const r = await call(api, "GET", `/api/admin/v1/system/jobs/runs?job=${job}&page=1&size=5`);
          return (r.items ?? r)[0]?.status ?? (r.items ?? r)[0]?.result;
        },
        { timeout: 90_000, intervals: [3_000] },
      )
      .toBe("SUCCEEDED");
  });

  // ---------------------------------------------------------------- 治理

  test("标签：定义、启用、打标、撤标、废弃、退役（存量清完才能退）", async ({ page }) => {
    const s = await shop();
    const code = `plat.e2e_${randomUUID().slice(0, 8).replace(/-/g, "")}`;
    await page.goto("/tags");
    await page.getByRole("button", { name: /新建/ }).first().click();
    const drawer = page.locator(".ant-drawer:visible, .ant-modal:visible").last();
    await drawer.getByLabel("编码").fill(code);
    await pick(page, "类别", /TAG|标签/);
    await pick(page, "值类型", /^是否$/);
    await pick(page, "适用实体", /^商品$/);
    await drawer.getByLabel("编码").click();
    await drawer.getByRole("button", { name: /保\s?存|创\s?建/ }).click();
    const row = page.getByRole("row").filter({ hasText: code });
    await row.getByRole("button", { name: button("启用") }).click();
    await expect.poll(async () => (await call(api, "GET", "/api/admin/v1/tags/definitions")).find((d: { code: string }) => d.code === code).status).toBe("ACTIVE");

    await page.getByRole("tab", { name: "打标", exact: true }).click();
    await pick(page, "实体类型", /^商品$/);
    await page.getByLabel("实体 ID").fill(s.offerId);
    await page.getByRole("button", { name: button("查询") }).click();
    const tagSelect = page.getByRole("combobox", { name: "标签", exact: true });
    await tagSelect.click();
    await tagSelect.fill(code);
    await page.locator(".ant-select-dropdown:visible .ant-select-item-option").filter({ hasText: code }).click();
    await page.getByRole("button", { name: /打\s?标|保\s?存/ }).first().click();
    await expect.poll(async () => JSON.stringify(await call(api, "GET", `/api/admin/v1/tags/entities/OFFER/${s.offerId}`))).toContain(code);

    await page.getByRole("tab", { name: "定义" }).click();
    await page.getByRole("row").filter({ hasText: code }).getByRole("button", { name: button("废弃") }).click();
    await popOk(page);
    await expect.poll(async () => (await call(api, "GET", "/api/admin/v1/tags/definitions")).find((d: { code: string }) => d.code === code).status).toBe("DEPRECATED");
    await page.reload();
    await page.getByRole("row").filter({ hasText: code }).getByRole("button", { name: button("退役") }).click();
    await popOk(page);
    await expect(page.locator(".ant-message")).toContainText(/.+/);
    expect((await call(api, "GET", "/api/admin/v1/tags/definitions")).find((d: { code: string }) => d.code === code).status).toBe("DEPRECATED");

    await page.getByRole("tab", { name: "打标", exact: true }).click();
    await pick(page, "实体类型", /^商品$/);
    await page.getByLabel("实体 ID").fill(s.offerId);
    await page.getByRole("button", { name: button("查询") }).click();
    await page.getByRole("row").filter({ hasText: code }).getByRole("button").first().click();
    await expect.poll(async () => JSON.stringify(await call(api, "GET", `/api/admin/v1/tags/entities/OFFER/${s.offerId}`))).not.toContain(code);
    await page.getByRole("tab", { name: "定义" }).click();
    await page.reload();
    await page.getByRole("row").filter({ hasText: code }).getByRole("button", { name: button("退役") }).click();
    await popOk(page);
    await expect.poll(async () => (await call(api, "GET", "/api/admin/v1/tags/definitions")).find((d: { code: string }) => d.code === code).status).toBe("RETIRED");
  });

  test("合规规则：草稿、提交、本人不能复核、另一人发布；结束恢复原内容", async ({ page, browser }) => {
    test.setTimeout(120_000);
    const base = "/api/admin/v1/listing/rule-sets";
    const published = (await call(api, "GET", base)).find((r: { status: string }) => r.status === "PUBLISHED");
    const word = `e2eword${randomUUID().slice(0, 8)}`;
    const second = await reviewer();
    try {
      await page.goto("/listing/rules");
      await page.getByRole("button", { name: /新建/ }).first().click();
      const draftRow = page.getByRole("row").filter({ hasText: "草稿" }).first();
      await expect(draftRow).toBeVisible();
      await draftRow.getByRole("button", { name: button("编辑") }).click();
      const content = { ...published.content, rules: [...published.content.rules, { code: `ops.${word}`, kind: "PROHIBITED", matchType: "WORD", pattern: word }] };
      await page.getByRole("switch", { name: "高级：编辑 JSON" }).click();
      await page.getByLabel("规则内容").fill(JSON.stringify(content));
      await page.getByLabel("备注").fill(`e2e ${word}`);
      await page.getByRole("button", { name: /保\s?存/ }).click();
      await toast(page, "已保存");
      const row = page.getByRole("row").filter({ hasText: `e2e ${word}` });
      await row.getByRole("button", { name: "提交复核" }).click();
      await expect(row.getByRole("button", { name: "复核发布" })).toBeDisabled();

      const ctx2 = await browser.newContext({ baseURL: ADMIN_URL, storageState: second.state, viewport: { width: 1440, height: 900 } });
      const p2 = await ctx2.newPage();
      await p2.goto("/listing/rules");
      await p2.getByRole("row").filter({ hasText: `e2e ${word}` }).getByRole("button", { name: "复核发布" }).click();
      await expect.poll(async () => (await call(api, "GET", base)).find((r: { status: string }) => r.status === "PUBLISHED").note).toBe(`e2e ${word}`);
      await ctx2.close();
    } finally {
      // 把规则内容恢复成运行前（新版本，内容相同）
      const now = (await call(api, "GET", base)).find((r: { status: string }) => r.status === "PUBLISHED");
      if (JSON.stringify(now.content) !== JSON.stringify(published.content)) {
        const d = await call(api, "POST", base, { content: published.content, note: "e2e restore" });
        const sub = await call(api, "POST", `${base}/${d.id}/submit`, { expectedVersion: d.version });
        await call(second.api, "POST", `${base}/${d.id}/approve`, { expectedVersion: sub.version });
      }
    }
    expect((await call(api, "GET", base)).find((r: { status: string }) => r.status === "PUBLISHED").content).toEqual(published.content);
  });

  test("工单队列：改分派方式与时限，结束恢复", async ({ page }) => {
    const base = "/api/admin/v1/cs/settings";
    const before = await call(api, "GET", base);
    const q = before.queues[0];
    const p = before.policies[0];
    const members = await call(api, "GET", `${base}/queues/${q.code}/members`);
    try {
      await page.goto("/cs/settings");
      await page.getByRole("row").filter({ hasText: q.name }).getByRole("button", { name: button("设置") }).click();
      const mode = q.assignMode === "LEAST_LOAD" ? /轮|最久/ : /最少|负载/;
      await pick(page, "分派方式", mode);
      await page.locator(".ant-modal:visible, .ant-drawer:visible").last().getByRole("button", { name: /保\s?存/ }).click();
      await toast(page, "已保存");
      await expect.poll(async () => (await call(api, "GET", base)).queues.find((x: { code: string }) => x.code === q.code).assignMode).not.toBe(q.assignMode);

      // 时限在第二个页签，队列显示名称；policies[0] 是该队列与优先级的第一行（之后的行是其他渠道）
      const policyQueue = before.queues.find((x: { code: string }) => x.code === p.queueCode)?.name ?? p.queueCode;
      await page.getByRole("tab", { name: "处理时限" }).click();
      await page.getByRole("row").filter({ hasText: policyQueue }).filter({ hasText: p.priority }).first().getByRole("button", { name: button("修改") }).click();
      const editor = page.locator(".ant-modal:visible, .ant-drawer:visible").last();
      await editor.getByLabel("首次响应分钟").fill(String(p.firstResponseMinutes + 1));
      await editor.getByRole("button", { name: /保\s?存/ }).click();
      await expect
        .poll(async () => (await call(api, "GET", base)).policies.some((x: { queueCode: string; priority: string; firstResponseMinutes: number }) => x.queueCode === p.queueCode && x.priority === p.priority && x.firstResponseMinutes === p.firstResponseMinutes + 1))
        .toBeTruthy();
    } finally {
      await call(api, "PUT", `${base}/queues/${q.code}`, { name: q.name, caseTypes: q.caseTypes, assignMode: q.assignMode, businessHours: q.businessHours, enabled: q.enabled });
      await call(api, "PUT", `${base}/queues/${q.code}/members`, { staffIds: members.map((m: { staffId: string }) => m.staffId) });
      await call(api, "POST", `${base}/policies`, p);
    }
    const after = await call(api, "GET", base);
    expect(after.queues.find((x: { code: string }) => x.code === q.code).assignMode).toBe(q.assignMode);
    expect(after.policies).toEqual(expect.arrayContaining([expect.objectContaining({ queueCode: p.queueCode, priority: p.priority, firstResponseMinutes: p.firstResponseMinutes })]));
  });

  test("技能包：暂存待复核（不发布；当前版本已发布时暂存被拒）", async ({ page }) => {
    const base = "/api/admin/v1/listing/skill-releases";
    type Release = { version: string; status: string };
    const before = (await call(api, "GET", base)) as Release[];
    // 环境里当前代码版本可能已发布（dev 上 1.6.0 已于 11-05 发布）：已发布 / 已废弃的版本不能再暂存（LISTING_SKILL_VERSION_PUBLISHED），
    // 用例按环境状态分两条路径断言，不改生产行为（验证修复 iteration-5 #596）
    const { buildVersion } = (await call(api, "GET", `${base}/overview`)) as { buildVersion: string };
    const current = before.find((r) => r.version === buildVersion);
    const alreadyPublished = current?.status === "PUBLISHED" || current?.status === "DEPRECATED";
    const stagingRows = before.filter((r) => r.status === "STAGED").length;
    await page.goto("/system/skill-releases");
    await page.getByRole("button", { name: "暂存当前版本" }).click();
    const modal = page.getByRole("dialog", { name: "暂存当前版本" });
    await expect(modal).toBeVisible();
    // 公网地址未配置时必填；用规划的开放平台域名（发布前协调人可按实际地址重新暂存）
    const url = modal.getByLabel("公网地址");
    if (await url.isVisible()) await url.fill("https://open.vsmall.cc");
    const staged = page.waitForResponse((r) => r.request().method() === "POST" && new URL(r.url()).pathname === base);
    await modal.getByRole("button", { name: button("暂存") }).click();
    const res = await staged;
    if (alreadyPublished) {
      // 已发布：后端 409 + 错误码，页面原样提示后端文案，弹窗留着可取消，不新增待复核行
      expect(res.status()).toBe(409);
      const body = (await res.json()) as { code: string; message: string };
      expect(body.code).toBe("LISTING_SKILL_VERSION_PUBLISHED");
      await toast(page, body.message);
      await expect(modal).toBeVisible();
      await modal.getByRole("button", { name: button("取消") }).click();
      // AntD Modal 关闭后默认保留 DOM（只隐藏），断言不可见而不是不存在
      await expect(modal).toBeHidden();
      const rejected = (await call(api, "GET", base)) as Release[];
      expect(rejected.filter((r) => r.status === "STAGED").length).toBe(stagingRows);
      expect(rejected.find((r) => r.version === buildVersion)?.status).toBe(current?.status);
    } else {
      expect(res.ok(), `stage → ${res.status()}`).toBeTruthy();
      await expect(modal).toHaveCount(0, { timeout: 20_000 });
      await expect(page.getByRole("row").filter({ hasText: "待复核" }).first()).toBeVisible({ timeout: 20_000 });
    }
    const after = (await call(api, "GET", base)) as Release[];
    expect(after.filter((r) => r.status === "PUBLISHED").length).toBe(before.filter((r) => r.status === "PUBLISHED").length);
  });
});
