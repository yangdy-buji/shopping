import { expect, test, type Page } from "@playwright/test";

/**
 * 购物车行内补选必选属性（变更 iteration-5 #410），桌面与手机视口各跑一遍：接口用 page.route 给固定组件树（与 CartPageAssembler 同形），
 * 不依赖后端；真实链路在 TradeChainIntegrationTest Order 8。手机上不能横向溢出，选择框与保存按钮要在视口内。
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
      "shop:1": { id: "shop:1", type: "shopGroup", data: { sellerId: "1", shopName: "Yuanyuan" }, actions: [] },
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
