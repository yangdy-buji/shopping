import { fireEvent, screen, waitFor, within } from "@testing-library/react";
import { beforeEach, describe, expect, it } from "vitest";
import { calls, lastCall, lastDialog, pick, renderPage, serve, session } from "../test-utils";
import { combinations, NewProductPage } from "./NewProductPage";
import { OfferPage } from "./OfferPage";
import { OffersPage } from "./OffersPage";
import { ShippingPage } from "./ShippingPage";
import { SubmissionsPage } from "./SubmissionsPage";

const api = "/api/seller/v1";
const usd = (amount: string) => ({ amount, currency: "USD" });
const row = { offerId: "11", productId: "5", title: "Mug", sellerSku: "MUG-1", status: "OFF_SHELF", reviewStatus: "APPROVED", price: usd("20.00"), stock: { available: "7", reserved: "2" } };
const type = (label: string | RegExp, value: string, root: HTMLElement = document.body) => fireEvent.change(within(root).getByLabelText(label), { target: { value } });

beforeEach(() => {
  calls.length = 0;
});

describe("商品列表", () => {
  it("批量上架：没成功的逐条说明原因", async () => {
    serve(session(), { path: `${api}/offers`, body: { items: [row], total: 1 } }, { method: "POST", path: `${api}/offers/on-shelf`, body: { succeeded: [], failed: [{ offerId: "11", reason: "还没有定价" }] } });
    renderPage(<OffersPage />, "/products");
    await screen.findByText("MUG-1");
    fireEvent.click(screen.getAllByRole("checkbox")[1]);
    fireEvent.click(screen.getByRole("button", { name: /上\s*架/ }));
    expect(await screen.findByText("Mug: 还没有定价")).toBeTruthy();
    expect(lastCall("POST", "/offers/on-shelf")?.body).toEqual({ offerIds: ["11"] });
  });

  it("改价：幅度大时再确认一次，用同一个幂等键", async () => {
    serve(session(), { path: `${api}/offers`, body: { items: [row], total: 1 } }, { method: "PUT", path: `${api}/offers/11/price`, body: { status: "NEED_CONFIRM", hits: ["DROP_OVER_LIMIT"] } });
    renderPage(<OffersPage />, "/products");
    fireEvent.click(await screen.findByRole("button", { name: "US$20.00" }));
    const d = await lastDialog();
    type("售价", "2.999", d);
    fireEvent.click(within(d).getByRole("button", { name: /保\s*存/ }));
    await within(d).findByText("请填写正确的金额，最多两位小数");
    type("售价", "2.99", d);
    fireEvent.click(within(d).getByRole("button", { name: /保\s*存/ }));
    await within(d).findByText("降价幅度较大");
    const first = lastCall("PUT", "/offers/11/price");
    serve(session(), { path: `${api}/offers`, body: { items: [row], total: 1 } }, { method: "PUT", path: `${api}/offers/11/price`, body: { status: "APPLIED" } });
    fireEvent.click(await within(d).findByRole("button", { name: /确认修改/ }));
    expect(await screen.findByText("新售价已生效")).toBeTruthy();
    const second = lastCall("PUT", "/offers/11/price");
    expect(first?.body).toEqual({ price: usd("2.99"), confirm: false });
    expect(second?.body).toEqual({ price: usd("2.99"), confirm: true });
    expect(second?.key).toBe(first?.key);
  });

  it("改库存：缺省填仓里实际件数，含已下单没发走的", async () => {
    serve(session(), { path: `${api}/offers`, body: { items: [row], total: 1 } }, { method: "PUT", path: `${api}/offers/11/stock`, body: {} });
    renderPage(<OffersPage />, "/products");
    fireEvent.click(await screen.findByRole("button", { name: "7" }));
    const d = await lastDialog();
    expect(within(d).getByLabelText("仓里实际有多少件")).toHaveProperty("value", "9");
    type("仓里实际有多少件", "15", d);
    fireEvent.click(within(d).getByRole("button", { name: /保\s*存/ }));
    await waitFor(() => expect(lastCall("PUT", "/offers/11/stock")?.body).toEqual({ onHand: "15" }));
  });
});

describe("产品还在审核", () => {
  const pending = { ...row, productId: undefined, price: undefined, stock: undefined, reviewStatus: "PENDING" };
  it("审核通过前不能设置售价和库存，只提示在等审核", async () => {
    serve(session(), { path: `${api}/offers/11`, body: { ...pending, blockers: [{ code: "PRODUCT_PENDING_REVIEW", message: "新产品还在审核中。" }] } });
    renderPage(<OfferPage />, "/products/11", {}, "/products/:offerId");
    expect(await screen.findByText("通过后就可以设置售价和库存")).toBeTruthy();
    expect(screen.queryByRole("button", { name: "修改售价" })).toBeNull();
    expect(screen.queryByRole("button", { name: "修改库存" })).toBeNull();
  });

  it("列表里也不给改价、改库存的入口", async () => {
    serve(session(), { path: `${api}/offers`, body: { items: [pending], total: 1 } });
    renderPage(<OffersPage />, "/products");
    await screen.findByText("MUG-1");
    expect(screen.queryByRole("button", { name: "去定价" })).toBeNull();
    expect(screen.getAllByText("—")).toHaveLength(2);
  });
});

describe("商品详情", () => {
  const offer = { ...row, productId: "5", version: 3, terms: { returnable: true, returnDays: 30, buyerPaysReturnShipping: true }, blockers: [{ code: "PRICE", field: "price", message: "还没有定价" }], variants: ["红"] };
  it("列出还差什么；保存销售设置带版本；提交资料修改", async () => {
    serve(session(), { path: `${api}/offers/11`, body: offer }, { method: "PUT", path: `${api}/offers/11`, body: {} }, { method: "POST", path: `${api}/products/5/suggestions`, body: {} });
    renderPage(<OfferPage />, "/products/11", {}, "/products/:offerId");
    expect(await screen.findByText("还没有定价")).toBeTruthy();
    expect(screen.getByRole("button", { name: /上\s*架/ })).toHaveProperty("disabled", true);
    type("商家货号", "MUG-2");
    fireEvent.click(screen.getByRole("button", { name: /保\s*存/ }));
    await waitFor(() => expect(lastCall("PUT", "/offers/11")?.body).toMatchObject({ sellerSku: "MUG-2", version: 3, terms: { returnDays: 30 } }));
    fireEvent.click(screen.getByRole("button", { name: "修改产品资料" }));
    const d = await lastDialog();
    type("新的商品描述", "Better mug", d);
    fireEvent.click(within(d).getByRole("button", { name: "提交审核" }));
    await waitFor(() => expect(lastCall("POST", "/products/5/suggestions")?.body).toEqual({ description: "Better mug" }));
  });

  it("不是自己的商品显示找不到", async () => {
    serve(session());
    renderPage(<OfferPage />, "/products/404", {}, "/products/:offerId");
    expect(await screen.findByText("找不到这个商品")).toBeTruthy();
  });
});

describe("发布商品", () => {
  const shipping = { path: `${api}/shipping`, body: { shipFrom: { line1: "x" }, freight: { chargeMode: "FIXED" } } };
  it("没设置发货地址时先引导去设置", async () => {
    serve(session(), { path: `${api}/shipping`, body: {} });
    renderPage(<NewProductPage />, "/products/new");
    expect(await screen.findByText("先设置发货地址和运费，再发布商品")).toBeTruthy();
  });

  it("找到同款直接加入自己的商品", async () => {
    serve(session(), shipping, { path: `${api}/products/match`, body: [{ productId: "5", title: "Mug", gtin: "012345678905" }] }, { method: "POST", path: `${api}/offers`, body: { offerId: "12" } });
    renderPage(<NewProductPage />, "/products/new", { "/products/12": "到详情了" });
    const search = await screen.findByPlaceholderText("条形码或商品名称");
    fireEvent.change(search, { target: { value: "012345678905" } });
    fireEvent.click(screen.getByRole("button", { name: /查\s*找/ }));
    fireEvent.click(await screen.findByRole("button", { name: "我也卖这个" }));
    expect(calls.some((c) => c.path.endsWith("/products/match?gtin=012345678905"))).toBe(true);
    const d = await lastDialog();
    type("商家货号", "M1", d);
    fireEvent.click(within(d).getByRole("button", { name: "加入我的商品" }));
    expect(await screen.findByText("到详情了")).toBeTruthy();
    expect(lastCall("POST", "/offers")?.body).toMatchObject({ productId: "5", sellerSku: "M1", terms: { returnable: true, returnDays: 30 } });
  });

  it("中国站：必须自己选是否支持 7 天无理由，不支持要选理由（cn-#167）", async () => {
    serve(session({ siteCountry: "CN" }), shipping, { path: `${api}/products/match`, body: [{ productId: "5", title: "Mug", gtin: "012345678905" }] }, { method: "POST", path: `${api}/offers`, body: { offerId: "12" } });
    renderPage(<NewProductPage />, "/products/new", { "/products/12": "到详情了" });
    fireEvent.change(await screen.findByPlaceholderText("条形码或商品名称"), { target: { value: "012345678905" } });
    fireEvent.click(screen.getByRole("button", { name: /查\s*找/ }));
    fireEvent.click(await screen.findByRole("button", { name: "我也卖这个" }));
    const d = await lastDialog();
    type("商家货号", "M1", d);
    const add = within(d).getByRole("button", { name: "加入我的商品" });
    fireEvent.click(add);
    expect(await within(d).findByText("必填")).toBeTruthy();
    expect(lastCall("POST", "/offers")).toBeUndefined();
    fireEvent.click(within(d).getByRole("radio", { name: "不支持" }));
    fireEvent.mouseDown(await within(d).findByLabelText("不支持的理由"));
    fireEvent.click(await screen.findByText("报纸、期刊", { selector: ".ant-select-item-option-content" }));
    fireEvent.click(add);
    expect(await screen.findByText("到详情了")).toBeTruthy();
    const terms = (lastCall("POST", "/offers")?.body as { terms: object }).terms;
    expect(terms).toMatchObject({ returnable: false, exemptReason: "PERIODICAL" });
    expect(terms).not.toHaveProperty("qualityHours");
  });

  it("填新产品：必填项没填不提交", async () => {
    serve(session(), shipping, { path: `${api}/products/categories`, body: [{ categoryId: "3", name: "Mugs", leaf: true }] }, { path: `${api}/products/brands`, body: [] });
    renderPage(<NewProductPage />, "/products/new");
    fireEvent.click(await screen.findByRole("button", { name: "没有同款，填写新产品" }));
    fireEvent.click(await screen.findByRole("button", { name: "提交审核" }));
    expect(await screen.findByText("请至少上传一张图片")).toBeTruthy();
    expect(lastCall("POST", "/products/submissions")).toBeUndefined();
  });

  it("规格取全部组合；没选规格只有一个", () => {
    const attrs = [
      { attributeId: "1", values: [{ valueId: "11", value: "红" }, { valueId: "12", value: "蓝" }] },
      { attributeId: "2", values: [{ valueId: "21", value: "大" }] },
    ];
    expect(combinations(attrs, {})).toEqual([[]]);
    expect(combinations(attrs, { 1: ["11", "12"], 2: ["21"] }).map((o) => o.map((x) => x.value).join("/"))).toEqual(["红/大", "蓝/大"]);
  });
});

describe("提交记录", () => {
  it("待审核的可以撤回", async () => {
    serve(session(), { path: `${api}/products/submissions`, body: { items: [{ submissionId: "8", type: "NEW_PRODUCT", status: "PENDING", offerIds: ["11"] }], total: 1 } }, { method: "POST", path: `${api}/products/submissions/8/withdraw`, status: 204 });
    renderPage(<SubmissionsPage />, "/products/submissions");
    fireEvent.click(await screen.findByRole("button", { name: /撤\s*回/ }));
    fireEvent.click(within(await lastDialog()).getByRole("button", { name: /撤\s*回/ }));
    await waitFor(() => expect(lastCall("POST", "/products/submissions/8/withdraw")).toBeTruthy());
  });
});

describe("发货设置", () => {
  it("美国站：保存地址与分地区运费", async () => {
    serve(
      session(),
      { path: `${api}/shipping`, body: { shipFrom: { contactName: "Ann", phone: "4155550100", line1: "1 Main", city: "Austin", state: "TX", postalCode: "78701", cutoffTime: "15:00:00", handlingDays: 2, version: 6 }, freight: { chargeMode: "BY_QUANTITY", firstFee: usd("5.00"), additionalFee: usd("1.00"), regions: [{ regionCodes: ["AK"], undeliverable: true }], version: 2 } } },
      { method: "PUT", path: `${api}/shipping`, body: {} },
    );
    renderPage(<ShippingPage />, "/shipping");
    fireEvent.click(await screen.findByRole("button", { name: "保存发货地址" }));
    await waitFor(() => expect(lastCall("PUT", "/shipping/ship-from")?.body).toMatchObject({ city: "Austin", state: "TX", cutoffTime: "15:00", handlingDays: 2, version: 6 }));
    type("每多一件", "2.00");
    fireEvent.click(screen.getByRole("button", { name: "保存运费" }));
    await waitFor(() =>
      expect(lastCall("PUT", "/shipping/freight")?.body).toEqual({ chargeMode: "BY_QUANTITY", firstFee: usd("5.00"), additionalFee: usd("2.00"), regions: [{ regionCodes: ["AK"], undeliverable: true }], version: 2 }),
    );
  });

  it("中国站：选省市区，金额用人民币", async () => {
    serve(
      session({ siteCountry: "CN", siteBusinessZone: "Asia/Shanghai" }),
      { path: `${api}/geo/regions?parent=330100`, body: [{ code: "330110", name: "余杭区", leaf: true }] },
      { path: `${api}/geo/regions?parent=330000`, body: [{ code: "330100", name: "杭州市", leaf: false }] },
      { path: `${api}/geo/regions`, body: [{ code: "330000", name: "浙江省", leaf: false }] },
      { path: `${api}/shipping`, body: {} },
      { method: "PUT", path: `${api}/shipping`, body: {} },
    );
    // 先取到会话，页面才知道是中国站
    renderPage(<ShippingPage />, "/shipping");
    await screen.findByLabelText("省份");
    type("联系人", "安");
    type("电话", "13800000000");
    await pick("省份", "浙江省");
    await waitFor(() => expect(screen.getByLabelText("城市")).toHaveProperty("disabled", false));
    await pick("城市", "杭州市");
    await waitFor(() => expect(screen.getByLabelText("区县")).toHaveProperty("disabled", false));
    await pick("区县", "余杭区");
    type("详细地址", "文一西路 1 号");
    fireEvent.click(screen.getByRole("button", { name: "保存发货地址" }));
    await waitFor(() => expect(lastCall("PUT", "/shipping/ship-from")?.body).toMatchObject({ regionCode: "330110", line1: "文一西路 1 号", handlingDays: 1 }));
    type("运费", "0");
    fireEvent.click(screen.getByRole("button", { name: "保存运费" }));
    await waitFor(() => expect(lastCall("PUT", "/shipping/freight")?.body).toMatchObject({ chargeMode: "FIXED", firstFee: { amount: "0", currency: "CNY" }, regions: [] }));
  });
});
