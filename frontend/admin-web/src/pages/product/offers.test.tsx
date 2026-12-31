import { cleanup, fireEvent, screen, waitFor, within } from "@testing-library/react";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { calls, lastDialog, pick, renderPage, serve } from "../../test-utils";
import { attributes, categories, template } from "./fixtures";
import { LibraryTab } from "./LibraryTab";
import { OffersPage } from "./OffersPage";
import { groupByProduct } from "./OffersTab";
import { toProductPayload } from "./ProductForm";

const offers = {
  items: [
    { offerId: "501", productId: "301", sellerSku: "BRZ-BLK", title: "Breeze Black", status: "DRAFT", contentReviewStatus: "PENDING", publishIntent: false },
    { offerId: "502", productId: "302", sellerSku: "BRZ-WHT", title: "Breeze White", status: "ON_SHELF", contentReviewStatus: "APPROVED", publishIntent: false },
    { offerId: "503", submissionId: "900", sellerSku: "BRZ10", title: "Breeze 10000", status: "DRAFT", contentReviewStatus: "PENDING", publishIntent: true },
  ],
  total: 3,
  page: 1,
  size: 20,
};
const detail = {
  offerId: "501",
  productId: "301",
  sellerSku: "BRZ-BLK",
  fulfillmentType: "PHYSICAL",
  returnPolicy: { returnable: true, returnDays: 30, buyerPaysReturnShipping: false, policyVersion: "v1" },
  status: "DRAFT",
  contentReviewStatus: "PENDING",
  version: 2,
  product: { productId: "301", title: "Coolio Breeze 8000 Black" },
  blockers: [
    { code: "NO_EFFECTIVE_PRICE", field: "price", message: "Set a price first." },
    { code: "OUT_OF_STOCK", field: "stock", message: "No sellable stock." },
  ],
};
const warranties = [{ termsId: "70", name: "1-year limited", durationDays: 365, coverage: "Parts", version: 1 }];
const brands = [{ brandId: "8", name: "Coolio", status: "ENABLED" }];

describe("商品管理", () => {
  beforeEach(() => {
    calls.length = 0;
  });
  afterEach(() => {
    cleanup();
    vi.unstubAllGlobals();
  });

  it("商品列表按产品分组：多规格合成一行，价格区间、库存合计、主图（后台验收 D4）", () => {
    const usd = (amount: string) => ({ amount, currency: "USD" });
    const rows = groupByProduct([
      { offerId: "1", productId: "P", sellerSku: "S-S", title: "Tee", mainImage: "a.jpg", unitPrice: usd("10.00"), available: 3 },
      { offerId: "2", productId: "Q", sellerSku: "Q-1", title: "Mug", unitPrice: usd("5.00") },
      { offerId: "3", productId: "P", sellerSku: "S-L", title: "Tee", unitPrice: usd("12.00"), available: 4 },
      { offerId: "4", sellerSku: "NEW", title: "Draft" },
    ]);
    expect(rows.map((r) => r.groupKey ?? r.offerId)).toEqual(["p:P", "2", "4"]);
    expect(rows[0]).toMatchObject({ variantCount: 2, mainImage: "a.jpg", available: 7, minPrice: usd("10.00"), maxPrice: usd("12.00") });
    expect(rows[0].children?.map((c) => c.offerId)).toEqual(["1", "3"]);
  });

  it("groupByProduct 每个尺码是一个产品时按款合并，标题用款名", () => {
    const usd = (amount: string) => ({ amount, currency: "USD" });
    const rows = groupByProduct([
      { offerId: "1", productId: "P1", familyId: "F", familyName: "Essential Tee", sellerSku: "T-S", title: "Essential Tee, Small", unitPrice: usd("26.00"), available: 40 },
      { offerId: "2", productId: "P2", familyId: "F", familyName: "Essential Tee", sellerSku: "T-M", title: "Essential Tee, Medium", unitPrice: usd("26.00"), available: 60 },
      { offerId: "3", productId: "P3", familyId: "G", sellerSku: "MUG", title: "Mug" },
    ]);
    expect(rows.map((r) => r.groupKey ?? r.offerId)).toEqual(["f:F", "3"]);
    expect(rows[0]).toMatchObject({ title: "Essential Tee", variantCount: 2, available: 100 });
  });

  it("toProductPayload 按模板转换属性", () => {
    const p = toProductPayload(
      { title: "T", gtin: "", variant: { "100": "1001" }, attr: { "200": 8000, "300": "Steel", "400": ["1", "2"] } },
      [
        { attributeId: "200", type: "KEY", inputType: "NUMBER" },
        { attributeId: "300", type: "NORMAL", inputType: "TEXT" },
        { attributeId: "400", type: "NORMAL", inputType: "MULTI" },
        { attributeId: "100", type: "VARIANT", inputType: "SINGLE" },
      ],
      ["100"],
    );
    expect(p.gtin).toBeUndefined();
    expect(p.variantAttrs).toEqual([{ attrId: "100", valueId: "1001" }]);
    expect(p.attrs).toEqual([{ attrId: "200", number: 8000 }, { attrId: "300", text: "Steel" }, { attrId: "400", valueIds: ["1", "2"] }]);
  });

  it("列表：上架失败显示原因、下架、编辑页展示前置条件并保存", async () => {
    serve(
      { method: "POST", path: "/api/admin/v1/offers/on-shelf", body: { succeeded: [], failed: { "501": "CONTENT_NOT_APPROVED,NO_EFFECTIVE_PRICE" } } },
      { method: "POST", path: "/api/admin/v1/offers/off-shelf", body: { succeeded: ["502"], failed: {} } },
      { method: "PUT", path: "/api/admin/v1/offers/501", body: { offerId: "501", version: 3, issues: [{ field: "price", code: "NO_EFFECTIVE_PRICE", message: "Set a price first." }], onShelf: false } },
      { path: "/api/admin/v1/offers/warranty-terms", body: warranties },
      { path: "/api/admin/v1/offers/501", body: detail },
      { path: "/api/admin/v1/offers?", body: offers },
    );
    renderPage(<OffersPage />);
    expect(await screen.findByText("BRZ-BLK")).toBeTruthy();
    expect(screen.getAllByRole("link", { name: "价格" })[0].getAttribute("href")).toBe("/prices?offerId=501");

    fireEvent.click(screen.getAllByRole("button", { name: /^上\s*架$/ })[0]);
    expect(await screen.findByText("未能上架：CONTENT_NOT_APPROVED,NO_EFFECTIVE_PRICE")).toBeTruthy();
    // 单行下架先确认（外部 review 2026-12-19）：确认前不发请求
    fireEvent.click(screen.getByRole("button", { name: /^下\s*架$/ }));
    expect(await screen.findByText("下架 BRZ-WHT？")).toBeTruthy();
    expect(calls.some((c) => c.path.endsWith("/offers/off-shelf"))).toBe(false);
    fireEvent.click(screen.getByRole("button", { name: "确认下架" }));
    expect(await screen.findByText("已下架")).toBeTruthy();
    expect(calls.find((c) => c.path.endsWith("/offers/off-shelf"))?.body).toMatchObject({ offerIds: ["502"] });

    fireEvent.click(screen.getAllByRole("button", { name: /编\s*辑/ })[0]);
    expect(await screen.findByText("暂不能上架")).toBeTruthy();
    expect(screen.getByText(/Set a price first\./)).toBeTruthy();
    const drawer = await lastDialog();
    fireEvent.click(within(drawer).getByRole("button", { name: /^保\s*存$/ }));
    await waitFor(() => expect(calls.some((c) => c.method === "PUT")).toBe(true));
    expect(calls.find((c) => c.method === "PUT")!.body).toMatchObject({
      version: 2,
      sellerSku: "BRZ-BLK",
      fulfillmentType: "PHYSICAL",
      returnPolicy: { returnable: true, returnDays: 30 },
    });

    fireEvent.change(screen.getByLabelText("搜索商品"), { target: { value: "BRZ10" } });
    fireEvent.keyDown(screen.getByLabelText("搜索商品"), { key: "Enter", code: "Enter" });
    await waitFor(() => expect(calls.some((c) => c.path.includes("keyword=BRZ10"))).toBe(true));
    await pick("状态筛选", "在售");
    await waitFor(() => expect(calls.some((c) => c.path.includes("status=ON_SHELF"))).toBe(true));
  });

  it("中国站：不支持 7 天无理由要选法定理由，鲜活易腐再填质量问题时限（cn-#145、cn-#167）", async () => {
    serve(
      { path: "/api/admin/v1/session", body: { staffId: "1", siteCountry: "CN", permissions: [] } },
      { method: "PUT", path: "/api/admin/v1/offers/501", body: { offerId: "501", version: 3, issues: [], onShelf: false } },
      { path: "/api/admin/v1/offers/warranty-terms", body: warranties },
      { path: "/api/admin/v1/offers/501", body: detail },
      { path: "/api/admin/v1/offers?", body: offers },
    );
    renderPage(<OffersPage />);
    fireEvent.click((await screen.findAllByRole("button", { name: /编\s*辑/ }))[0]);
    const no = await screen.findByRole("radio", { name: "不支持" });
    expect(screen.getByRole<HTMLInputElement>("radio", { name: "支持" }).checked).toBe(true);
    expect(screen.queryByLabelText("质量问题申请时限（小时）")).toBeNull();
    fireEvent.click(no);
    const save = within(await lastDialog()).getByRole("button", { name: /^保\s*存$/ });
    await screen.findByLabelText("不支持的理由");
    fireEvent.click(save);
    await waitFor(() => expect(document.querySelector(".ant-form-item-explain-error")).toBeTruthy());
    expect(calls.some((c) => c.method === "PUT")).toBe(false);
    await pick("不支持的理由", "鲜活易腐商品（如果蔬、鲜花）");
    fireEvent.change(await screen.findByLabelText("质量问题申请时限（小时）"), { target: { value: "24" } });
    fireEvent.click(save);
    await waitFor(() => expect(calls.some((c) => c.method === "PUT")).toBe(true));
    expect(calls.find((c) => c.method === "PUT")!.body).toMatchObject({ returnPolicy: { returnable: false, returnDays: 0, exemptReason: "PERISHABLE", qualityHours: 24 } });
  });

  it("编辑抽屉关闭保护：没改直接关；改过字段后关闭先确认，继续编辑保留、放弃才关（外部 review 2026-12-19）", async () => {
    serve(
      { path: "/api/admin/v1/offers/warranty-terms", body: warranties },
      { path: "/api/admin/v1/offers/501", body: detail },
      { path: "/api/admin/v1/offers?", body: offers },
    );
    renderPage(<OffersPage />);
    const openDrawer = async () => {
      fireEvent.click((await screen.findAllByRole("button", { name: /编\s*辑/ }))[0]);
      expect(await screen.findByText("暂不能上架")).toBeTruthy();
      return lastDialog();
    };
    const closeButton = (drawer: HTMLElement) => drawer.querySelector(".ant-drawer-close")!;

    // 没改：直接关，不弹确认
    let drawer = await openDrawer();
    fireEvent.click(closeButton(drawer));
    await waitFor(() => expect(screen.queryByText("暂不能上架")).toBeNull());
    expect(screen.queryAllByText("有未保存的修改，确定放弃？")).toEqual([]);

    // 改过：先确认
    drawer = await openDrawer();
    fireEvent.change(within(drawer).getByLabelText("附加说明"), { target: { value: "2026 款" } });
    fireEvent.click(closeButton(drawer));
    expect((await screen.findAllByText("有未保存的修改，确定放弃？")).length).toBeGreaterThan(0);
    fireEvent.click(screen.getAllByRole("button", { name: "继续编辑" }).at(-1)!);
    expect(screen.getByText("暂不能上架")).toBeTruthy();
    expect((within(drawer).getByLabelText("附加说明") as HTMLInputElement).value).toBe("2026 款");

    fireEvent.click(closeButton(drawer));
    fireEvent.click((await screen.findAllByRole("button", { name: "放弃修改" })).at(-1)!);
    await waitFor(() => expect(screen.queryByText("暂不能上架")).toBeNull());
  });

  it("批量上下架：勾选后确认，逐条显示结果与失败原因（管理后台 #28，变更 iteration-5 #793）", async () => {
    serve(
      { method: "POST", path: "/api/admin/v1/offers/off-shelf", body: { succeeded: ["502"], failed: { "501": "当前状态不允许此操作。" } } },
      { method: "POST", path: "/api/admin/v1/offers/on-shelf", body: { succeeded: [], failed: { "501": "商品内容未通过审核。", "503": "还没有生效的售价，请先设价。" } } },
      { path: "/api/admin/v1/offers?", body: offers },
    );
    renderPage(<OffersPage />);
    expect(await screen.findByText("BRZ-BLK")).toBeTruthy();
    const batchOff = screen.getByRole("button", { name: "批量下架（0）" });
    expect(batchOff.hasAttribute("disabled")).toBe(true);

    fireEvent.click(screen.getByLabelText("选择 BRZ-BLK"));
    fireEvent.click(screen.getByLabelText("选择 BRZ-WHT"));
    fireEvent.click(screen.getByRole("button", { name: "批量下架（2）" }));
    const dialog = await lastDialog();
    expect(within(dialog).getByText("BRZ-BLK、BRZ-WHT")).toBeTruthy();
    fireEvent.change(within(dialog).getByLabelText("下架原因（选填，记入操作日志）"), { target: { value: "季末清仓" } });
    fireEvent.click(within(dialog).getByRole("button", { name: "确认下架" }));
    await waitFor(() => expect(calls.some((c) => c.method === "POST" && c.path.endsWith("/off-shelf"))).toBe(true));
    expect(calls.find((c) => c.path.endsWith("/off-shelf"))!.body).toEqual({ offerIds: ["501", "502"], reason: "季末清仓" });
    expect(await screen.findByText("成功 1 件，失败 1 件")).toBeTruthy();
    expect(screen.getByText("当前状态不允许此操作。", { exact: false })).toBeTruthy();
    // 操作后清空勾选
    expect(screen.getByRole("button", { name: "批量上架（0）" }).hasAttribute("disabled")).toBe(true);
    fireEvent.click(within(await lastDialog()).getByRole("button", { name: /close|关闭/i }));

    fireEvent.click(screen.getByLabelText("选择 BRZ-BLK"));
    fireEvent.click(screen.getByLabelText("选择 BRZ10"));
    fireEvent.click(screen.getByRole("button", { name: "批量上架（2）" }));
    // 上一个弹窗的关闭动画在 jsdom 里不结束，新弹窗按可访问性查询会被判为隐藏，这里按文字取按钮
    fireEvent.click((await screen.findByText("确认上架")).closest("button")!);
    await waitFor(() => expect(calls.some((c) => c.method === "POST" && c.path.endsWith("/on-shelf"))).toBe(true));
    expect(calls.find((c) => c.path.endsWith("/on-shelf"))!.body).toEqual({ offerIds: ["501", "503"] });
    expect(await screen.findByText("成功 0 件，失败 2 件")).toBeTruthy();
    expect(screen.getByText("还没有生效的售价，请先设价。", { exact: false })).toBeTruthy();
  });

  it("删除：在售的没有删除按钮；单个删除先确认，批量删除逐条给失败原因（变更 iteration-5 #1054）", async () => {
    serve(
      { method: "POST", path: "/api/admin/v1/offers/delete", body: { succeeded: ["501"], failed: { "503": "商品正在审核，请先撤回或驳回提交。" } } },
      { path: "/api/admin/v1/offers", body: offers },
    );
    renderPage(<OffersPage />);
    await screen.findByText("BRZ-BLK");
    // 三个商品里 502 在售
    const buttons = screen.getAllByRole("button", { name: /^删\s*除$/ });
    expect(buttons).toHaveLength(2);
    fireEvent.click(buttons[0]);
    expect(await screen.findByText("删除 BRZ-BLK？")).toBeTruthy();
    expect(calls.some((c) => c.path.endsWith("/offers/delete"))).toBe(false);
    fireEvent.click(screen.getByRole("button", { name: "确认删除" }));
    await waitFor(() => expect(calls.find((c) => c.path.endsWith("/offers/delete"))?.body).toEqual({ offerIds: ["501"] }));
    expect(await screen.findByText("已删除")).toBeTruthy();

    fireEvent.click(screen.getByRole("checkbox", { name: "选择 BRZ-BLK" }));
    fireEvent.click(screen.getByRole("checkbox", { name: "选择 BRZ10" }));
    fireEvent.click(screen.getByRole("button", { name: "批量删除（2）" }));
    const dialog = await lastDialog();
    expect(within(dialog).getByText(/删除后不能恢复/)).toBeTruthy();
    fireEvent.click(within(dialog).getByRole("button", { name: "确认删除" }));
    await waitFor(() => expect(calls.filter((c) => c.path.endsWith("/offers/delete")).at(-1)?.body).toEqual({ offerIds: ["501", "503"] }));
    expect(await screen.findByText("批量删除结果")).toBeTruthy();
    expect(screen.getByText(/商品正在审核/)).toBeTruthy();
  });

  it("产品库：停产的产品可以删除，封禁的没有操作（变更 iteration-5 #1054）", async () => {
    serve(
      { method: "DELETE", path: "/api/admin/v1/product-library/products/301", status: 204 },
      { path: "/api/admin/v1/product-library/families", body: { items: [{ familyId: "30", name: "Breeze", productCount: 2, status: "ACTIVE" }], total: 1 } },
      {
        path: "/api/admin/v1/product-library/products",
        body: { items: [{ productId: "301", title: "Old", status: "RETIRED" }, { productId: "302", title: "Recalled", status: "BLOCKED" }], total: 2 },
      },
      { path: "/api/admin/v1/offers", body: offers },
    );
    renderPage(<LibraryTab />);
    fireEvent.click(await screen.findByText("Breeze"));
    await screen.findByText("Recalled");
    fireEvent.click(screen.getByRole("button", { name: /^删\s*除$/ }));
    const dialog = await lastDialog();
    fireEvent.click(within(dialog).getByRole("button", { name: "确认删除" }));
    await waitFor(() => expect(calls.some((c) => c.method === "DELETE" && c.path.endsWith("/products/301"))).toBe(true));
  });

  it("能力设置：有权限才显示；勾选带 version 提交（变更 iteration-5 #338）", async () => {
    serve(
      { path: "/api/admin/v1/session", body: { staffId: "1", permissions: ["product:offer:capability"] } },
      { method: "PUT", path: "/api/admin/v1/offers/501/capabilities", body: { version: 3 } },
      { path: "/api/admin/v1/offers/warranty-terms", body: warranties },
      { path: "/api/admin/v1/offers/501", body: { ...detail, notSearchable: false, priceHidden: true } },
      { path: "/api/admin/v1/offers?", body: offers },
    );
    renderPage(<OffersPage />);
    expect(await screen.findByText("BRZ-BLK")).toBeTruthy();
    fireEvent.click(screen.getAllByRole("button", { name: /编\s*辑/ })[0]);
    fireEvent.click(await screen.findByLabelText("不可搜索"));
    await waitFor(() => {
      const c = calls.find((x) => x.path.endsWith("/501/capabilities"));
      expect(c?.body).toEqual({ notSearchable: true, priceHidden: true, expectedVersion: 2 });
    });
  });

  it("按标签筛选：请求带 tag；取不到定义时不显示筛选（变更 iteration-5 #483）", async () => {
    serve(
      { path: "/api/admin/v1/tags/definitions", body: [{ code: "plat.final_sale" }, { code: "plat.oversize" }] },
      { path: "/api/admin/v1/offers?", body: offers },
    );
    renderPage(<OffersPage />);
    await screen.findByLabelText("标签筛选");
    await pick("标签筛选", "plat.oversize");
    await waitFor(() => expect(calls.some((c) => c.path.includes("tag=plat.oversize"))).toBe(true));
    cleanup();
    serve({ path: "/api/admin/v1/offers?", body: offers });
    renderPage(<OffersPage />);
    await screen.findByText("Breeze Black");
    expect(screen.queryByLabelText("标签筛选")).toBeNull();
  });

  it("能力设置：没有权限不显示", async () => {
    serve(
      { path: "/api/admin/v1/session", body: { staffId: "1", permissions: ["product:offer"] } },
      { path: "/api/admin/v1/offers/warranty-terms", body: warranties },
      { path: "/api/admin/v1/offers/501", body: detail },
      { path: "/api/admin/v1/offers?", body: offers },
    );
    renderPage(<OffersPage />);
    expect(await screen.findByText("BRZ-BLK")).toBeTruthy();
    fireEvent.click(screen.getAllByRole("button", { name: /编\s*辑/ })[0]);
    expect(await screen.findByText("暂不能上架")).toBeTruthy();
    expect(screen.queryByLabelText("不可搜索")).toBeNull();
  });

  it("新建：匹配产品库命中后只填经营信息", async () => {
    serve(
      { method: "POST", path: "/api/admin/v1/product-library/match", body: [{ productId: "301", familyId: "201", title: "Coolio Breeze 8000 Black", matchedBy: "GTIN", score: 1, alreadyHasMyOffer: false, status: "ACTIVE" }] },
      { method: "POST", path: "/api/admin/v1/offers", status: 201, body: { offerId: "510", version: 0, issues: [], onShelf: false } },
      { path: "/api/admin/v1/offers/warranty-terms", body: warranties },
      { path: "/api/admin/v1/offers?", body: { items: [], total: 0, page: 1, size: 20 } },
    );
    renderPage(<OffersPage />);
    fireEvent.click(await screen.findByRole("button", { name: "新建商品" }));
    const drawer = await lastDialog();
    fireEvent.change(within(drawer).getByLabelText("GTIN"), { target: { value: "036000291452" } });
    fireEvent.click(within(drawer).getByRole("button", { name: "匹配产品库" }));
    expect(await within(drawer).findByText("Coolio Breeze 8000 Black")).toBeTruthy();
    fireEvent.click(within(drawer).getByRole("button", { name: /选\s*择/ }));
    expect(await within(drawer).findByText("产品：Coolio Breeze 8000 Black")).toBeTruthy();
    fireEvent.change(within(drawer).getByLabelText("商家 SKU"), { target: { value: "BRZ-NEW" } });
    await pick("保修条款", "1-year limited（365 天）", drawer);
    fireEvent.click(within(drawer).getByLabelText("保存后立即上架"));
    fireEvent.click(within(drawer).getByRole("button", { name: /创\s*建/ }));
    await waitFor(() => expect(calls.some((c) => c.method === "POST" && c.path === "/api/admin/v1/offers")).toBe(true));
    expect(calls.find((c) => c.path === "/api/admin/v1/offers")!.body).toMatchObject({
      productId: "301",
      sellerSku: "BRZ-NEW",
      warrantyTermsId: "70",
      publishNow: true,
      publishIntent: false,
    });
  });

  it("新建：未命中时提交新产品，再以草稿保存（审核通过后自动上架）", async () => {
    serve(
      { method: "POST", path: "/api/admin/v1/product-library/match", body: [] },
      { method: "POST", path: "/api/admin/v1/product-library/submissions", status: 201, body: { id: "900" } },
      { method: "POST", path: "/api/admin/v1/offers", status: 400, body: { code: "COMMON_INVALID_ARGUMENT", message: "Return policy is required." } },
      { path: "/api/admin/v1/catalog/categories/11/template", body: template },
      { path: "/api/admin/v1/catalog/categories", body: categories },
      { path: "/api/admin/v1/catalog/brands", body: brands },
      { path: "/api/admin/v1/catalog/attributes", body: attributes },
      { path: "/api/admin/v1/offers/warranty-terms", body: [] },
      { path: "/api/admin/v1/offers?", body: { items: [], total: 0, page: 1, size: 20 } },
    );
    renderPage(<OffersPage />);
    fireEvent.click(await screen.findByRole("button", { name: "新建商品" }));
    const drawer = await lastDialog();
    fireEvent.change(within(drawer).getByLabelText("关键词"), { target: { value: "breeze 10000" } });
    fireEvent.click(within(drawer).getByRole("button", { name: "匹配产品库" }));
    expect(await within(drawer).findByText("产品库中没有匹配的产品")).toBeTruthy();
    fireEvent.click(within(drawer).getByRole("button", { name: "未命中：提交新产品" }));
    await pick("类目", "Window AC", drawer);
    fireEvent.change(await within(drawer).findByLabelText("cooling_btu"), { target: { value: "10000" } });
    fireEvent.change(within(drawer).getByLabelText("款名"), { target: { value: "Breeze 10000" } });
    fireEvent.change(within(drawer).getByLabelText("标题"), { target: { value: "Coolio Breeze 10000" } });
    fireEvent.click(within(drawer).getByRole("button", { name: "提交审核" }));
    expect(await within(drawer).findByText(/新产品待审核：Breeze 10000/)).toBeTruthy();
    const submitted = calls.find((c) => c.path.endsWith("/submissions"))!.body as { categoryId: string; variants: { attrs: unknown[] }[] };
    expect(submitted.categoryId).toBe("11");
    expect(submitted.variants[0].attrs).toEqual([{ attrId: "200", number: 10000 }]);
    fireEvent.change(within(drawer).getByLabelText("商家 SKU"), { target: { value: "BRZ10-BLK" } });
    expect(within(drawer).queryByLabelText("保存后立即上架")).toBeNull();
    fireEvent.click(within(drawer).getByRole("button", { name: /创\s*建/ }));
    expect(await screen.findByText("Return policy is required.")).toBeTruthy();
    expect(calls.find((c) => c.path === "/api/admin/v1/offers")!.body).toMatchObject({ submissionId: "900", publishIntent: true });
  });

  it("产品库：建款、建产品、停产", async () => {
    const family = { familyId: "201", categoryId: "11", brandId: "8", brandName: "Coolio", name: "Breeze 8000", variantAttrIds: ["100"], status: "ACTIVE", productCount: 1, version: 0 };
    serve(
      { method: "POST", path: "/api/admin/v1/product-library/families", status: 201, body: { id: "202" } },
      { method: "POST", path: "/api/admin/v1/product-library/products/301/retire", status: 204 },
      { method: "POST", path: "/api/admin/v1/product-library/products", status: 201, body: { productId: "303", version: 0, issues: [{ code: "MAIN_IMAGE_MISSING", message: "Add a main image." }] } },
      { path: "/api/admin/v1/product-library/families", body: { items: [family], total: 1, page: 1, size: 50 } },
      { path: "/api/admin/v1/product-library/products", body: { items: [{ productId: "301", familyId: "201", title: "Breeze Black", gtin: "00036000291452", status: "ACTIVE", variantAttrs: [{ attrId: "100", valueId: "1001", value: "Black" }] }], total: 1, page: 1, size: 50 } },
      { path: "/api/admin/v1/catalog/categories/11/template", body: template },
      { path: "/api/admin/v1/catalog/categories", body: categories },
      { path: "/api/admin/v1/catalog/brands", body: brands },
      { path: "/api/admin/v1/catalog/attributes", body: attributes },
      { path: "/api/admin/v1/offers?", body: { items: [], total: 0, page: 1, size: 20 } },
    );
    renderPage(<OffersPage />);
    fireEvent.click(screen.getByRole("tab", { name: "产品库" }));
    fireEvent.click(await screen.findByText("Breeze 8000"));
    expect(await screen.findByText("Breeze Black")).toBeTruthy();

    fireEvent.click(screen.getByRole("button", { name: "新建款" }));
    let dialog = await lastDialog();
    await pick("类目", "Window AC", dialog);
    await pick("品牌", "Coolio", dialog);
    fireEvent.change(within(dialog).getByLabelText("款名"), { target: { value: "Breeze 12000" } });
    fireEvent.click(within(dialog).getByRole("button", { name: /保\s*存/ }));
    await waitFor(() => expect(calls.some((c) => c.method === "POST" && c.path.endsWith("/families"))).toBe(true));
    expect(calls.find((c) => c.path.endsWith("/families") && c.method === "POST")!.body).toMatchObject({ categoryId: "11", brandId: "8", name: "Breeze 12000" });

    fireEvent.click(screen.getByRole("button", { name: "新建产品" }));
    dialog = await lastDialog();
    fireEvent.change(within(dialog).getByLabelText("标题"), { target: { value: "Breeze White" } });
    await pick("变体 color", "White", dialog);
    fireEvent.change(await within(dialog).findByLabelText("cooling_btu"), { target: { value: "8000" } });
    fireEvent.click(within(dialog).getByRole("button", { name: /保\s*存/ }));
    expect(await screen.findByText("Add a main image.")).toBeTruthy();
    expect(calls.find((c) => c.method === "POST" && c.path.endsWith("/products"))!.body).toMatchObject({
      familyId: "201",
      type: "GOODS",
      brandId: "8",
      variantAttrs: [{ attrId: "100", valueId: "1002" }],
      attrs: [{ attrId: "200", number: 8000 }],
    });

    fireEvent.click(screen.getByRole("button", { name: /停\s*产/ }));
    fireEvent.click(await screen.findByRole("button", { name: /确\s*定|OK/ }));
    await waitFor(() => expect(calls.some((c) => c.path.endsWith("/retire"))).toBe(true));
  });

  it("产品库：提修改建议只提交改过的标题（变更 iteration-5 #341）", async () => {
    const family = { familyId: "201", categoryId: "11", brandId: "8", brandName: "Coolio", name: "Breeze 8000", variantAttrs: [], status: "ACTIVE", version: 1 };
    serve(
      { method: "POST", path: "/api/admin/v1/product-library/edit-suggestions", status: 201, body: { id: "9" } },
      { path: "/api/admin/v1/product-library/families", body: { items: [family], total: 1, page: 1, size: 50 } },
      { path: "/api/admin/v1/product-library/products", body: { items: [{ productId: "301", familyId: "201", title: "Breeze Black", status: "ACTIVE" }], total: 1, page: 1, size: 50 } },
      { path: "/api/admin/v1/catalog/categories", body: categories },
      { path: "/api/admin/v1/offers?", body: { items: [], total: 0, page: 1, size: 20 } },
      { path: "/api/admin/v1/offers/warranty-terms", body: warranties },
    );
    renderPage(<OffersPage />);
    fireEvent.click(await screen.findByRole("tab", { name: "产品库" }));
    fireEvent.click(await screen.findByText("Breeze 8000"));
    fireEvent.click(await screen.findByRole("button", { name: "提修改建议" }));
    const dialog = await lastDialog();
    fireEvent.change(within(dialog).getByLabelText("标题"), { target: { value: "Breeze Black 2" } });
    fireEvent.click(within(dialog).getByRole("button", { name: "提交审核" }));
    await waitFor(() => {
      const c = calls.find((x) => x.path.endsWith("/edit-suggestions"));
      expect(c?.body).toMatchObject({ productId: "301", fields: { title: "Breeze Black 2" } });
    });
  });

  it("保修条款与品牌授权提交", async () => {
    serve(
      { method: "POST", path: "/api/admin/v1/offers/warranty-terms", status: 201, body: { id: "71" } },
      { method: "POST", path: "/api/admin/v1/offers/brand-authorizations", status: 201, body: { id: "80" } },
      { path: "/api/admin/v1/offers/warranty-terms", body: warranties },
      { path: "/api/admin/v1/catalog/brands", body: brands },
      { path: "/api/admin/v1/offers?", body: { items: [], total: 0, page: 1, size: 20 } },
    );
    renderPage(<OffersPage />);
    fireEvent.click(screen.getByRole("tab", { name: "保修与品牌授权" }));
    expect(await screen.findByText("1-year limited")).toBeTruthy();
    fireEvent.change(screen.getByLabelText("保修名称"), { target: { value: "2-year" } });
    fireEvent.change(screen.getByLabelText("保修天数"), { target: { value: "730" } });
    fireEvent.change(screen.getByLabelText("保修范围"), { target: { value: "All parts" } });
    fireEvent.click(screen.getByRole("button", { name: "新增条款" }));
    await waitFor(() => expect(calls.some((c) => c.method === "POST" && c.path.endsWith("/warranty-terms"))).toBe(true));
    expect(calls.find((c) => c.path.endsWith("/warranty-terms") && c.method === "POST")!.body).toEqual({ name: "2-year", durationDays: 730, coverage: "All parts", enabled: true });

    await pick("授权品牌", "Coolio");
    await pick("授权类型", "授权经销商");
    fireEvent.change(screen.getByPlaceholderText("https://…"), { target: { value: "http://localhost:9100/shop-media/auth.pdf" } });
    fireEvent.click(screen.getByRole("button", { name: /提\s*交/ }));
    await waitFor(() => expect(calls.some((c) => c.path.endsWith("/brand-authorizations"))).toBe(true));
    expect(calls.find((c) => c.path.endsWith("/brand-authorizations"))!.body).toMatchObject({
      brandId: "8",
      authType: "AUTHORIZED_DEALER",
      evidence: ["http://localhost:9100/shop-media/auth.pdf"],
    });
  });
});
