import { randomUUID } from "node:crypto";
import { expect, test, type APIRequestContext, type Page } from "@playwright/test";
import { adminContext, BACKEND, seedProduct, type SeededProduct } from "./support/admin";

/**
 * 结算（真实后端，不用替身）：买家 OTP 登录 → 详情页加购 → 购物车去结算 → 结算页显示运费、销售税（stripe-mock 阶段为州基础税率估算）与应付
 * → 未配置 Stripe 可发布密钥时显示“支付未配置”且 Pay 禁用 → 经同一会话提交到后端的 stripe-mock 收银台（同步确认为固定样例），支付结果页显示可验证的状态。
 *
 * 需要：E2E_BACKEND_URL / E2E_ADMIN_PASSWORD（同 product.spec），E2E_BASE_URL 指向经网关的买家站（页面与 /api/buyer 同域，如 http://localhost:8000），
 * E2E_MAILPIT_URL 指向该环境的 Mailpit（读取登录验证码，如 http://localhost:8025）。任一缺失时跳过。
 */
const MAILPIT = process.env.E2E_MAILPIT_URL;

test.describe("结算", () => {
  test.skip(
    !BACKEND || !MAILPIT || !process.env.E2E_BASE_URL,
    "需要真实后端：E2E_BACKEND_URL、E2E_ADMIN_PASSWORD、E2E_BASE_URL（经网关的买家站）与 E2E_MAILPIT_URL",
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

  test("加购 → 结算显示金额与税 → 支付未配置 → stripe-mock 收银台的支付结果", async ({ page }) => {
    test.setTimeout(90_000);
    const email = `e2e.checkout.${randomUUID().slice(0, 8)}@example.test`;
    await buyerLogin(page, email);
    await buyerPost(page, "/api/buyer/v1/addresses", {
      address: {
        receiverName: "E2E Buyer",
        phone: "+13035550100",
        country: "US",
        region: "CO",
        city: "Denver",
        // 门牌号随机：待付款配额按标准化地址计数（每个地址最多 3 张待付款订单），重复运行不互相占用
        line1: `${1000 + Math.floor(Math.random() * 8000)} Glenarm Pl`,
        postalCode: "80202",
      },
      verified: false,
      isDefault: true,
    });

    await page.goto(p.canonicalPath);
    await page.getByRole("button", { name: "Add to cart" }).click();
    await expect(page.getByText("Added to your cart.")).toBeVisible();
    await page.goto("/cart");
    await expect(page.getByTestId("cart-subtotal")).toHaveText("$199.00");
    await page.getByRole("button", { name: "Check out" }).click();
    await expect(page).toHaveURL(/\/checkout\?sid=/);

    const summary = page.getByRole("complementary", { name: "Order summary" });
    await expect(summary.getByTestId("pay-amount")).toHaveText(/^\$\d+\.\d{2}$/);
    await expect(summary.getByText("Sales tax")).toBeVisible();
    await expect(summary.getByText("Shipping", { exact: true })).toBeVisible();
    await expect(page.getByTestId("ship-to")).toContainText("Denver");
    // stripe-mock 阶段税为州基础税率估算，结算页提示
    await expect(page.getByText(/Sales tax is estimated/)).toBeVisible();
    // 未配置可发布密钥：支付区“支付未配置”，Pay 禁用
    await expect(page.getByTestId("payment-unconfigured")).toBeVisible();
    await expect(summary.getByRole("button", { name: "Pay" })).toBeDisabled();

    // 同一会话经后端提交（页面不能生成 ConfirmationToken）：订单落单，支付经 stripe-mock，同步确认返回固定样例
    const sid = new URL(page.url()).searchParams.get("sid")!;
    const session = await buyerGet(page, `/api/buyer/v1/checkout/sessions/${sid}`);
    const pay = session.components.summary.data.payAmount;
    expect(await summary.getByTestId("pay-amount").textContent()).toBe(`$${pay.amount}`);
    const submitted = await buyerPost(page, `/api/buyer/v1/checkout/sessions/${sid}/submit`, {
      expectVersion: session.version,
      submitToken: session.components.submitBar.data.submitToken,
      expectedPayAmount: pay,
      paymentMethod: { methodType: "CARD", confirmationRef: `ctoken_e2e_${randomUUID().slice(0, 8)}` },
    });
    expect(submitted.parentOrderNo).toMatch(/^P\d+$/);
    expect(["FAILED", "PROCESSING", "REQUIRES_ACTION", "SUCCEEDED"]).toContain(submitted.paymentStatus);

    await page.goto(`/checkout/result?parent=${encodeURIComponent(submitted.parentOrderNo)}`);
    await expect(
      page.getByRole("heading", {
        level: 1,
        name: /Payment didn.t go through|We.re confirming your payment|Thank you, your order is placed/,
      }),
    ).toBeVisible();
  });
});

async function xsrf(page: Page): Promise<string> {
  let token = (await page.context().cookies()).find((c) => c.name === "XSRF-TOKEN")?.value;
  if (!token) {
    await page.request.get("/api/buyer/v1/auth/providers");
    token = (await page.context().cookies()).find((c) => c.name === "XSRF-TOKEN")?.value;
  }
  return token ?? "";
}

async function buyerGet(page: Page, path: string) {
  const res = await page.request.get(path);
  expect(res.ok(), `GET ${path} → ${res.status()} ${await res.text()}`).toBeTruthy();
  return res.json();
}

async function buyerPost(page: Page, path: string, data: unknown) {
  const res = await page.request.post(path, { data, headers: { "X-XSRF-TOKEN": await xsrf(page) } });
  expect(res.ok(), `POST ${path} → ${res.status()} ${await res.text()}`).toBeTruthy();
  const text = await res.text();
  return text ? JSON.parse(text) : null;
}

/** OTP 登录：验证码从该环境的 Mailpit 读取（邮件主题含 6 位码）。会话 Cookie 落在页面的浏览器上下文里。 */
async function buyerLogin(page: Page, email: string) {
  const sent = await buyerPost(page, "/api/buyer/v1/auth/otp/send", { email });
  let code: string | undefined;
  await expect
    .poll(
      async () => {
        const res = await fetch(`${MAILPIT}/api/v1/search?query=${encodeURIComponent(`to:"${email}"`)}`);
        const body = (await res.json()) as { messages?: Array<{ Subject: string }> };
        code = body.messages?.map((m) => /(\d{6})/.exec(m.Subject)?.[1]).find(Boolean);
        return code;
      },
      { timeout: 20_000 },
    )
    .toBeTruthy();
  await buyerPost(page, "/api/buyer/v1/auth/otp/verify", { challengeId: sent.challengeId, email, code });
}
