import { randomUUID } from "node:crypto";
import { expect, test, type APIRequestContext, type Page } from "@playwright/test";
import { ADMIN_STATE, adminContext, BACKEND, call, priceChange } from "./support/admin";
import { addAddress, buyerGet, buyerLogin, buyerPost, MAILPIT } from "./support/buyer";
import { CHANNELS_READY, paySucceeded } from "./support/channels";

/**
 * 迭代 5 切片 5A / 5B 新页面的最小 E2E（波次 1 遗留修复 W1F，变更 iteration-5 #189；真实后端，不用替身）：
 * 券包（我的服务券、动态核销码）→ 管理后台核销台（输入动态核销码查券并核销，不含摄像头扫码）→ 首次核销后写评价 → 商品页展示。
 *
 * 管理后台经 E2E_ADMIN_URL（缺省 E2E_BACKEND_URL；nightly 的 8001 网关同时提供 admin-web 与 /api/admin）。
 * 需要：同 aftersale.spec（E2E_BACKEND_URL、E2E_ADMIN_PASSWORD、E2E_BASE_URL、E2E_MAILPIT_URL、E2E_STRIPE_WEBHOOK_SECRET、
 * E2E_EASYPOST_MOCK_URL、E2E_COMPOSE_PROJECT）。任一缺失时跳过。
 */
const ADMIN_URL = process.env.E2E_ADMIN_URL ?? BACKEND;

test.describe("服务券与评价", () => {
  test.skip(
    !BACKEND || !MAILPIT || !process.env.E2E_BASE_URL || !CHANNELS_READY,
    "需要真实后端与本地模拟渠道：E2E_BACKEND_URL、E2E_ADMIN_PASSWORD、E2E_BASE_URL、E2E_MAILPIT_URL、E2E_STRIPE_WEBHOOK_SECRET、E2E_EASYPOST_MOCK_URL、E2E_COMPOSE_PROJECT",
  );

  let api: APIRequestContext;

  test.beforeAll(async () => {
    api = await adminContext();
  });

  test.afterAll(async () => {
    await api?.dispose();
  });

  test("券包 → 核销台核销 → 写评价 → 商品页展示", async ({ page, browser }) => {
    test.setTimeout(180_000);
    const seeded = await seedVoucher(api);
    await buyerLogin(page, `e2e.voucher.${randomUUID().slice(0, 8)}@example.test`);
    await addAddress(page);
    const orderNo = await placeAndPay(page, seeded.offerId);

    let voucherNo = "";
    await test.step("券包：列表、详情、二维码与备用码", async () => {
      await page.goto("/account/vouchers");
      await expect(page.getByRole("heading", { level: 1, name: "Your vouchers" })).toBeVisible();
      await expect(page.getByText(seeded.title)).toBeVisible();
      await page.locator('a[href^="/account/vouchers/"]').first().click();
      await expect(page.getByRole("heading", { level: 1, name: seeded.title })).toBeVisible();
      await expect(page.getByLabel("QR code to show at the store")).toBeVisible();
      await page.getByRole("button", { name: "Can't scan? Show backup code" }).click();
      await expect(page.getByText("Backup code:")).toBeVisible();
      voucherNo = (await buyerGet(page, `/api/buyer/v1/orders/${orderNo}/vouchers`))[0].voucherNo;
    });

    await test.step("核销台：动态核销码查券并核销", async () => {
      const { token } = await buyerPost(page, `/api/buyer/v1/vouchers/${voucherNo}/redeem-token`, {});
      const adminBrowser = await browser.newContext({ baseURL: ADMIN_URL, storageState: ADMIN_STATE });
      const desk = await adminBrowser.newPage();
      await desk.goto("/fulfillment/vouchers");
      // 下拉是虚拟列表（role=option 只有无障碍占位的两行），门店多时靠搜索定位
      const store = desk.getByRole("combobox", { name: "门店" });
      await store.click();
      await store.fill(seeded.storeName);
      await desk.locator(".ant-select-item-option", { hasText: seeded.storeName }).click();
      await desk.getByLabel("动态核销码").fill(token);
      await desk.getByRole("button", { name: /查\s?券/ }).click();
      await expect(desk.getByText(voucherNo)).toBeVisible();
      await desk.getByRole("button", { name: /确认核销/ }).click();
      await expect(desk.getByText(/已核销 1 次/)).toBeVisible();
      await adminBrowser.close();
      await expect
        .poll(async () => (await buyerGet(page, `/api/buyer/v1/vouchers/${voucherNo}`)).voucher.remainingUses, { timeout: 20_000 })
        .toBe(1);
    });

    const content = `Quick and friendly service ${randomUUID().slice(0, 8)}`;
    await test.step("评价提交：首次核销后出现待评价", async () => {
      await expect
        .poll(
          async () => {
            await page.goto("/account/reviews");
            // 列表是客户端取数：先等标题区渲染出来，否则 count 总是 0
            await page.getByRole("heading", { name: "Review your purchases" }).waitFor();
            await page.getByTestId("pending-item").first().waitFor({ timeout: 3_000 }).catch(() => undefined);
            return page.getByRole("button", { name: "Write a review" }).count();
          },
          { timeout: 30_000, intervals: [2_000] },
        )
        .toBeGreaterThan(0);
      await page.getByRole("button", { name: "Write a review" }).first().click();
      const form = page.getByRole("form", { name: "Write a review" });
      await form.getByRole("button", { name: "5 stars" }).click();
      await form.getByLabel("Your review").fill(content);
      await form.getByRole("button", { name: "Submit" }).click();
      await expect(page.getByRole("region", { name: "Reviews you wrote" }).getByText(content)).toBeVisible();
    });

    await test.step("评价展示：商品页评价区", async () => {
      const family = await buyerGet(page, `/api/buyer/v1/product-families/${seeded.familyId}`);
      await expect
        .poll(
          async () => {
            await page.goto(family.canonicalUrl);
            const review = page.locator("#main").getByTestId("review").filter({ hasText: content });
            await review.first().waitFor({ timeout: 3_000 }).catch(() => undefined);
            return review.count();
          },
          { timeout: 30_000, intervals: [2_000] },
        )
        .toBe(1);
      await expect(page.locator("#main").getByTestId("rating-summary")).toBeVisible();
    });
  });

  /** 后台建门店与服务券商品（2 次、过期自动退）：款 → 产品 → offer → 内容审核 → 设价 → 上架。名称带随机后缀，两个项目互不干扰。 */
  async function seedVoucher(admin: APIRequestContext) {
    const tag = randomUUID().slice(0, 8);
    const storeName = `E2E Wash ${tag}`;
    const store = (
      await call(admin, "POST", "/api/admin/v1/merchant/stores", {
        name: storeName,
        address: "500 Broadway",
        city: "Oakland",
        state: "CA",
        zip: "94607",
        timezone: "America/Los_Angeles",
      })
    ).id as string;
    const root = (await call(admin, "POST", "/api/admin/v1/catalog/categories", { name: `E2E Services ${tag}` })).id;
    const leaf = (
      await call(admin, "POST", "/api/admin/v1/catalog/categories", {
        parentId: root,
        name: "Car wash",
        taxCode: "txcd_20030000",
      })
    ).id;
    const brand = (await call(admin, "POST", "/api/admin/v1/catalog/brands", { name: `Washbrand ${tag}` })).id;
    const title = `E2E Wash Pass ${tag}`;
    const familyId = (
      await call(admin, "POST", "/api/admin/v1/product-library/families", {
        categoryId: leaf,
        brandId: brand,
        name: title,
        variantAttrIds: [],
      })
    ).id as string;
    const productId = (
      await call(admin, "POST", "/api/admin/v1/product-library/products", {
        requestId: `e2e-${tag}`,
        familyId,
        type: "VIRTUAL",
        modelNumber: `E2E-${tag}`,
        title,
        variantAttrs: [],
        attrs: [],
        mainImage: "http://localhost:9100/shop-media/product/e2e-wash.jpg",
      })
    ).productId as string;
    const offerId = (
      await call(admin, "POST", "/api/admin/v1/offers", {
        sellerSku: `E2E-${tag}`,
        productId,
        fulfillmentType: "VOUCHER",
        fulfillmentConfig: {
          totalUses: 2,
          validDays: 30,
          storeIds: [store],
          maxUsesPerRedemption: 1,
          refundPolicy: "EXPIRE_AUTO_REFUND",
        },
        returnPolicy: { returnable: false, returnDays: 0, buyerPaysReturnShipping: false, policyVersion: "v1" },
        publishIntent: true,
      })
    ).offerId as string;
    await call(admin, "POST", `/api/admin/v1/product-reviews/offers/${offerId}/content-review`, { approve: true });
    await call(admin, "POST", "/api/admin/v1/prices/changes", priceChange(offerId, "40.00"));
    await expect
      .poll(async () => (await call(admin, "GET", `/api/admin/v1/offers/${offerId}`)).status, { timeout: 20_000 })
      .toBe("ON_SHELF");
    return { offerId, familyId, title, storeName };
  }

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
    // 发券即交付：子单到 SHIPPED（买家文案 Ready to use）
    await expect
      .poll(async () => (await buyerGet(page, `/api/buyer/v1/orders/${orderNo}`)).status, { timeout: 30_000 })
      .toBe("SHIPPED");
    return orderNo;
  }
});
