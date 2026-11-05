import AxeBuilder from "@axe-core/playwright";
import { expect, test, type APIRequestContext } from "@playwright/test";
import { adminContext, BACKEND, call, priceChange, seedProduct, type SeededProduct } from "./support/admin";

/**
 * 商品详情（直接访问详情页，以及从搜索结果进入详情）。真实后端、不用替身：数据经管理后台接口建立，改价也走后台接口。
 * 每个 worker（desktop / mobile 项目）各建一个款，互不干扰。
 */
test.describe("商品详情", () => {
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

  test("渲染：标题、价格、可售、canonical 与 JSON-LD，无严重无障碍问题", async ({ page }) => {
    const res = await page.goto(p.canonicalPath);
    expect(res?.status()).toBe(200);
    await expect(page.getByRole("heading", { level: 1, name: p.title })).toBeVisible();
    // 限定 #main：Suspense 流式替换的瞬间，未清理的隐藏节点 S:1 里还有一份，严格模式会立即报错
    await expect(page.locator("#main").getByTestId("unit-price")).toHaveText("Price: $199.00");
    await expect(page.locator("#main").getByTestId("availability")).toHaveText("In stock");
    await expect(page.getByRole("button", { name: "Add to cart" })).toBeEnabled();
    // 图文已净化
    await expect(page.locator("#main").getByTestId("detail-html")).toContainText("Whisper-quiet tower fan");
    expect(await page.locator("#main").getByTestId("detail-html").innerHTML()).not.toContain("script");

    const canonical = await page.locator('link[rel="canonical"]').getAttribute("href");
    expect(canonical).toMatch(new RegExp(`${p.canonicalPath}$`));
    const ld = JSON.parse((await page.locator('#main script[type="application/ld+json"]').textContent()) ?? "{}");
    expect(ld).toMatchObject({
      "@type": "Product",
      name: p.title,
      sku: p.blackId,
      offers: { price: "199.00", priceCurrency: "USD", availability: "https://schema.org/InStock" },
    });

    const results = await new AxeBuilder({ page }).withTags(["wcag2a", "wcag2aa", "wcag21aa"]).analyze();
    const serious = results.violations.filter((v) => v.impact === "serious" || v.impact === "critical");
    expect(serious, JSON.stringify(serious, null, 2)).toEqual([]);
  });

  test("变体切换：URL 带 v、可分享，不整页刷新；canonical 仍指向款页", async ({ page }) => {
    await page.goto(p.canonicalPath);
    await page.evaluate(() => ((window as unknown as { __marker: number }).__marker = 1));
    await page.getByRole("link", { name: "White (unavailable)" }).click();
    await expect(page).toHaveURL(new RegExp(`\\?v=${p.whiteId}$`));
    await expect(page.getByRole("heading", { level: 1 })).toContainText("Breezy Tower Fan White");
    await expect(page.locator("#main").getByTestId("availability")).toHaveText("Currently unavailable");
    expect(await page.evaluate(() => (window as unknown as { __marker?: number }).__marker)).toBe(1);
    // 客户端导航时元数据替换的瞬间新旧两个标签并存，等到只剩一个再读
    await expect(page.locator('link[rel="canonical"]')).toHaveCount(1);
    expect(await page.locator('link[rel="canonical"]').getAttribute("href")).toMatch(new RegExp(`${p.canonicalPath}$`));

    // 分享出去的地址直接打开同样是该变体
    const shared = await page.context().newPage();
    expect((await shared.goto(`${p.canonicalPath}?v=${p.whiteId}`))?.status()).toBe(200);
    await expect(shared.getByRole("heading", { level: 1 })).toContainText("White");
    await shared.close();
  });

  test("元数据在 <head>（Google 不认 body 里的 canonical；功能验证 #392）", async ({ request }) => {
    const html = await (await request.get(p.canonicalPath, { headers: { "User-Agent": "Mozilla/5.0 Chrome/130 Safari/537" } })).text();
    const head = html.slice(0, html.indexOf("</head>"));
    expect(head).toContain('rel="canonical"');
    expect(head).toContain("<title>");
  });

  test("规范地址：slug 不一致 301、v 不属于该款 301 到款页、不存在 404", async ({ request }) => {
    const wrongSlug = await request.get(`/p/old-name-${p.familyId}?v=${p.blackId}`, { maxRedirects: 0 });
    expect(wrongSlug.status()).toBe(301);
    const to = new URL(wrongSlug.headers()["location"], "http://base.invalid");
    expect(to.pathname + to.search).toBe(`${p.canonicalPath}?v=${p.blackId}`);
    const foreignV = await request.get(`${p.canonicalPath}?v=1`, { maxRedirects: 0 });
    expect(foreignV.status()).toBe(301);
    expect(new URL(foreignV.headers()["location"], "http://base.invalid").pathname).toBe(p.canonicalPath);
    expect((await request.get("/p/nothing-here-1", { maxRedirects: 0 })).status()).toBe(404);
    expect((await request.get("/p/no-id", { maxRedirects: 0 })).status()).toBe(404);
  });

  test("从搜索进入详情：搜索结果卡片链接到款页的本变体", async ({ page, request }) => {
    // 后端没有接 OpenSearch 时（如只起 MySQL / Redis 的本地 E2E 环境）搜索返回 503，此用例跳过
    const probe = await request.get(`/api/buyer/v1/catalog/search?q=${encodeURIComponent(p.title)}`);
    test.skip(probe.status() === 503, "搜索不可用：后端未连接 OpenSearch");
    // 上架后由事件驱动写索引，稍等片刻再出现在结果里
    await expect
      .poll(
        async () => {
          await page.goto(`/search?q=${encodeURIComponent(p.title)}`);
          // 结果区随服务端流式渲染到达（有 loading 骨架），先等标题出现再数链接
          await page.getByRole("heading", { level: 1, name: /Results for/ }).waitFor();
          return page.getByRole("link", { name: new RegExp(p.title) }).count();
        },
        { timeout: 30_000, intervals: [1_000] },
      )
      .toBeGreaterThan(0);
    await page.getByRole("link", { name: new RegExp(p.title) }).first().click();
    await expect(page).toHaveURL(new RegExp(`${p.canonicalPath}\\?v=${p.blackId}$`));
    await expect(page.getByRole("heading", { level: 1, name: p.title })).toBeVisible();
    await expect(page.locator("#main").getByTestId("unit-price")).toHaveText("Price: $199.00");
  });

  test("运营改价后刷新即见新价", async ({ page }) => {
    await page.goto(p.canonicalPath);
    await expect(page.locator("#main").getByTestId("unit-price")).toHaveText("Price: $199.00");
    await call(api, "POST", "/api/admin/v1/prices/changes", priceChange(p.offerId, "189.00"));
    await page.reload();
    await expect(page.locator("#main").getByTestId("unit-price")).toHaveText("Price: $189.00");
    const ld = JSON.parse((await page.locator('#main script[type="application/ld+json"]').textContent()) ?? "{}");
    expect(ld.offers.price).toBe("189.00");
  });

  test("下架 200 标缺货；封禁 410", async ({ page, request }) => {
    await call(api, "POST", "/api/admin/v1/offers/off-shelf", { offerIds: [p.offerId], reason: "e2e" });
    const off = await page.goto(`${p.canonicalPath}?v=${p.blackId}`);
    expect(off?.status()).toBe(200);
    await expect(page.locator("#main").getByTestId("availability")).toHaveText("Currently unavailable");
    const ld = JSON.parse((await page.locator('#main script[type="application/ld+json"]').textContent()) ?? "{}");
    expect(ld.offers.availability).toBe("https://schema.org/OutOfStock");

    await call(api, "POST", `/api/admin/v1/product-library/products/${p.blackId}/block`, { reason: "e2e recall" });
    const gone = await request.get(`${p.canonicalPath}?v=${p.blackId}`, { maxRedirects: 0 });
    expect(gone.status()).toBe(410);
    await page.goto(`${p.canonicalPath}?v=${p.blackId}`);
    await expect(page.getByRole("heading", { level: 1, name: "This item is no longer available" })).toBeVisible();
  });
});
