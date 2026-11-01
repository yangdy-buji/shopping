import AxeBuilder from "@axe-core/playwright";
import { expect, test, type APIRequestContext } from "@playwright/test";
import { adminContext, BACKEND, seedProduct, type SeededProduct } from "./support/admin";

// 冒烟不启动后端：交易页面只断言结构、缓存头与 CSP，不断言数据
test("cart page renders without a backend and is not cached", async ({ page, request }) => {
  await page.goto("/cart");
  await expect(page.getByRole("heading", { level: 1, name: "Cart" })).toBeVisible();
  const res = await request.get("/cart");
  expect(res.headers()["cache-control"]).toContain("no-store");
});

test("re-pay route uses strict CSP that only allows Stripe", async ({ request }) => {
  const res = await request.get("/pay?parent=P1");
  const csp = res.headers()["content-security-policy"];
  expect(csp).toContain("https://js.stripe.com");
  expect(csp).toContain("frame-src https://js.stripe.com");
  expect(res.headers()["cache-control"]).toContain("no-store");
});

test("orders page is not cached and not indexed", async ({ request }) => {
  const res = await request.get("/orders");
  expect(res.headers()["cache-control"]).toContain("no-store");
  expect(await res.text()).toContain("noindex");
});

/** 真实后端：游客在商品详情加购，购物车按店铺分组显示该商品与预估小计，无严重无障碍问题。 */
test.describe("游客购物车", () => {
  test.skip(!BACKEND, "需要真实后端：设置 E2E_BACKEND_URL、E2E_ADMIN_PASSWORD，且 buyer-web 的 API_INTERNAL_URL 指向同一后端");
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

  test("加购后购物车显示商品与小计", async ({ page }) => {
    await page.goto(p.canonicalPath);
    await page.getByRole("button", { name: "Add to cart" }).click();
    await expect(page.getByText("Added to your cart.")).toBeVisible();
    await page.goto("/cart");
    await expect(page.getByText(p.title).first()).toBeVisible();
    await expect(page.getByTestId("cart-subtotal")).toHaveText("$199.00");
    const results = await new AxeBuilder({ page }).withTags(["wcag2a", "wcag2aa", "wcag21aa"]).analyze();
    const serious = results.violations.filter((v) => v.impact === "serious" || v.impact === "critical");
    expect(serious, JSON.stringify(serious, null, 2)).toEqual([]);
  });
});
