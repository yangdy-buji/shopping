import { cleanup, fireEvent, screen, waitFor, within } from "@testing-library/react";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { calls, lastDialog, pick, renderPage, serve } from "../../test-utils";
import { CouponsTab } from "./CouponsTab";
import { PromotionsPage, promotionActions, toPromotionRequest } from "./PromotionsPage";
import { describeScope, toScope } from "./ScopeFields";
import { CodesModal, IssueModal, templateActions, toTemplateRequest } from "./TemplatesTab";
import { describePromotion, describeTemplate, errorText, money, toIso, toLocal, usd } from "./promotionApi";

const m = (amount: string) => ({ amount, currency: "USD" });
const promotions = {
  items: [
    { id: "5", type: "ORDER_THRESHOLD", name: "Spend more", tiers: [{ threshold: m("100.00"), discount: m("10.00") }], startAt: "2026-12-01T08:00:00Z", budget: m("1000.00"), budgetUsed: m("10.00"), bearer: "PLATFORM", status: "ACTIVE", version: 1 },
    { id: "6", type: "FREE_SHIPPING", name: "Ship free", tiers: [], freeShippingThreshold: m("35.00"), startAt: "2026-12-01T08:00:00Z", endAt: "2026-12-31T08:00:00Z", bearer: "SELLER", status: "DRAFT", version: 0 },
  ],
  total: 2,
  page: 1,
  size: 20,
};
const templates = {
  items: [
    { id: "9", name: "$5 off", type: "AMOUNT_OFF", purpose: "MARKETING", faceValue: m("5.00"), threshold: m("50.00"), validityType: "RELATIVE", validDays: 30, issuedCount: 3, perUserLimit: 1, distribution: "CLAIM", newBuyerOnly: true, stackWithThreshold: true, returnOnRefund: true, budget: m("500.00"), usedAmount: m("15.00"), bearer: "PLATFORM", status: "ACTIVE", version: 1 },
    { id: "10", name: "Code 10%", type: "PERCENT_OFF", purpose: "MARKETING", percentOff: "10", maxDiscount: m("20.00"), threshold: m("0.00"), validityType: "FIXED", validFrom: "2026-12-01T08:00:00Z", validTo: "2026-12-31T08:00:00Z", issuedCount: 0, perUserLimit: 1, distribution: "CODE", bearer: "PLATFORM", status: "DRAFT", version: 0 },
    { id: "1", name: "Service credit", type: "AMOUNT_OFF", purpose: "COMPENSATION", threshold: m("0.00"), validityType: "RELATIVE", validDays: 365, issuedCount: 2, perUserLimit: 1000000, distribution: "ISSUE", bearer: "PLATFORM", status: "ACTIVE", version: 0 },
  ],
  total: 3,
  page: 1,
  size: 20,
};

beforeEach(() => {
  calls.length = 0;
});
afterEach(() => {
  cleanup();
  vi.unstubAllGlobals();
});

describe("营销工具函数", () => {
  it("描述、金额、时间与状态按钮", () => {
    expect(describePromotion(promotions.items[0])).toBe("满 $100.00 减 $10.00");
    expect(describePromotion(promotions.items[1])).toBe("满 $35.00 包邮");
    expect(describeTemplate(templates.items[0])).toBe("满 $50.00 减 $5.00");
    expect(describeTemplate(templates.items[1])).toBe("无门槛 减 10%（封顶 $20.00）");
    expect(describeTemplate({ type: "SHIPPING_OFF", threshold: m("0.00") })).toBe("无门槛 免运费");
    expect(describeTemplate({ type: "SHIPPING_OFF", faceValue: m("8.00") })).toBe("无门槛 运费减 $8.00");
    expect(money(undefined)).toBe("—");
    expect(usd(" ")).toBeUndefined();
    expect(toIso(undefined)).toBeUndefined();
    expect(toLocal(undefined)).toBeUndefined();
    expect(toIso(toLocal("2026-12-01T08:00:00.000Z"))).toBe("2026-12-01T08:00:00.000Z");
    expect(errorText(new Error("x"), "fb")).toBe("fb");
    expect(promotionActions("DRAFT").map((a) => a.status)).toEqual(["ACTIVE", "ENDED"]);
    expect(promotionActions("ACTIVE").map((a) => a.status)).toEqual(["PAUSED", "ENDED"]);
    expect(promotionActions("ENDED")).toEqual([]);
    expect(templateActions("PAUSED").map((a) => a.status)).toEqual(["ACTIVE", "ENDED"]);
    expect(templateActions("ACTIVE").map((a) => a.status)).toEqual(["PAUSED", "ENDED"]);
  });

  it("表单转请求", () => {
    expect(
      toPromotionRequest({ type: "ORDER_THRESHOLD", name: "A", tiers: [{ threshold: "100", discount: "10" }], bearer: "PLATFORM", budget: "500" }),
    ).toMatchObject({ tiers: [{ threshold: m("100"), discount: m("10") }], budget: m("500"), freeShippingThreshold: undefined, includeSalePrice: true });
    expect(toPromotionRequest({ type: "FREE_SHIPPING", name: "B", bearer: "SELLER" })).toMatchObject({ tiers: undefined, freeShippingThreshold: m("0") });
    // 圈品：商品、类目、标签（后台验收 D5）；都不选不限范围
    expect(toPromotionRequest({ type: "FREE_SHIPPING", name: "B", bearer: "SELLER" }).scope).toBeUndefined();
    expect(
      toPromotionRequest({ type: "FREE_SHIPPING", name: "B", bearer: "SELLER", productIds: ["11"], categoryIds: ["5"], tagCodes: [] }).scope,
    ).toEqual({ productIds: ["11"], categoryIds: ["5"], tagCodes: undefined });
    expect(
      toTemplateRequest({ name: "T", type: "PERCENT_OFF", percentOff: "10", maxDiscount: "20", validityType: "RELATIVE", validDays: 30, distribution: "CLAIM", bearer: "PLATFORM" }),
    ).toMatchObject({ faceValue: undefined, percentOff: "10", maxDiscount: m("20"), validDays: 30, perUserLimit: 1, stackWithThreshold: true, returnOnRefund: true, newBuyerOnly: false });
    expect(
      toTemplateRequest({ name: "T", type: "AMOUNT_OFF", faceValue: "5", validityType: "FIXED", validFrom: "2026-12-01T00:00", validTo: "2026-12-31T00:00", distribution: "CODE", bearer: "SELLER", stackWithThreshold: false, returnOnRefund: false, newBuyerOnly: true, perUserLimit: 2 }),
    ).toMatchObject({ faceValue: m("5"), percentOff: undefined, validDays: undefined, stackWithThreshold: false, returnOnRefund: false, newBuyerOnly: true, perUserLimit: 2 });
    // 全站可用只对平台出钱的商品券有效（变更 iteration-5 #1067）
    const site = { name: "T", type: "AMOUNT_OFF", faceValue: "5", validityType: "RELATIVE", validDays: 30, distribution: "CLAIM", bearer: "PLATFORM", crossSeller: true };
    expect(toTemplateRequest(site).crossSeller).toBe(true);
    expect(toTemplateRequest({ ...site, bearer: "SELLER" }).crossSeller).toBe(false);
    expect(toTemplateRequest({ ...site, type: "SHIPPING_OFF" }).crossSeller).toBe(false);
  });
});

describe("适用范围", () => {
  it("说明文字", () => {
    expect(describeScope(undefined)).toBe("全场通用");
    expect(describeScope({ productIds: [], includeServices: false })).toBe("全场通用");
    expect(describeScope({ excludeProductIds: ["1"] })).toBe("全场通用（部分商品除外）");
    expect(describeScope({ productIds: ["1", "2"], categoryIds: ["5"], excludeOfferIds: ["3"] })).toBe("2 个商品、1 个类目（部分商品除外）");
  });

  it("带回表单不能改的条件，只有选全场通用才清空", () => {
    const initial = { productIds: ["1"], brandIds: ["8"], offerIds: ["9"], excludeTagCodes: ["plat.x"], includeServices: true };
    expect(toScope({ scopeMode: "LIMITED", productIds: ["2"] }, initial)).toMatchObject({ productIds: ["2"], brandIds: ["8"], offerIds: ["9"], excludeTagCodes: ["plat.x"], includeServices: true });
    expect(toScope({ scopeMode: "ALL", productIds: ["1"] }, initial)).toEqual({ includeServices: true });
    expect(toScope({ scopeMode: "ALL" }, { productIds: ["1"] })).toBeUndefined();
  });
});

describe("满减与包邮", () => {
  it("列表、上线 / 暂停、数据、新建满减", async () => {
    serve(
      { method: "POST", path: "/api/admin/v1/promotion/promotions/5/status", status: 204 },
      { method: "POST", path: "/api/admin/v1/promotion/promotions", body: { id: "7" } },
      { path: "/api/admin/v1/promotion/stats", body: { ordersUsed: 2, discountTotal: m("20.00"), netDiscount: m("18.00"), refundRate: "0.1000", issued: 0, used: 2, budgetUsed: m("20.00") } },
      { path: "/api/admin/v1/promotion/promotions", body: promotions },
    );
    renderPage(<PromotionsPage />);
    expect(await screen.findByText("Spend more")).toBeTruthy();
    expect(screen.getByText("满 $100.00 减 $10.00")).toBeTruthy();
    expect(screen.getByText("$10.00 / $1000.00")).toBeTruthy();
    expect(screen.getByText("不限")).toBeTruthy();

    const row = screen.getByText("Spend more").closest("tr")!;
    fireEvent.click(within(row).getByRole("button", { name: /暂\s*停/ }));
    fireEvent.click(await screen.findByRole("button", { name: /确\s*定|OK/ }));
    await waitFor(() => expect(calls.some((c) => c.path.endsWith("/promotions/5/status"))).toBe(true));
    expect(calls.find((c) => c.path.endsWith("/promotions/5/status"))?.body).toEqual({ status: "PAUSED" });

    fireEvent.click(within(row).getByRole("button", { name: /数\s*据/ }));
    expect(await screen.findByText("$18.00")).toBeTruthy();

    fireEvent.click(screen.getByRole("button", { name: "新建活动" }));
    const dialog = await lastDialog();
    fireEvent.change(within(dialog).getByLabelText("名称"), { target: { value: "Holiday" } });
    fireEvent.change(within(dialog).getByLabelText("门槛1"), { target: { value: "50.00" } });
    fireEvent.change(within(dialog).getByLabelText("优惠1"), { target: { value: "5.00" } });
    fireEvent.click(within(dialog).getByRole("button", { name: "增加阶梯" }));
    fireEvent.change(within(dialog).getByLabelText("门槛2"), { target: { value: "100.00" } });
    fireEvent.change(within(dialog).getByLabelText("优惠2"), { target: { value: "15.00" } });
    fireEvent.change(within(dialog).getByLabelText("开始时间"), { target: { value: "2026-12-10T09:00" } });
    fireEvent.change(within(dialog).getByLabelText("预算"), { target: { value: "800" } });
    fireEvent.click(within(dialog).getByRole("button", { name: /确\s*定|OK/ }));
    await waitFor(() => expect(calls.some((c) => c.method === "POST" && c.path.endsWith("/promotion/promotions"))).toBe(true));
    const body = calls.find((c) => c.method === "POST" && c.path.endsWith("/promotion/promotions"))!.body as Record<string, unknown>;
    expect(body).toMatchObject({ type: "ORDER_THRESHOLD", name: "Holiday", budget: m("800"), bearer: "PLATFORM" });
    expect((body.tiers as unknown[]).length).toBe(2);
  });

  it("中国站：活动与券模板表单的金额标签都用 ¥，没有 $（cn-trial 复测）", async () => {
    serve(
      { path: "/api/admin/v1/session", body: { staffId: "1", permissions: ["*"], siteCountry: "CN" } },
      { path: "/api/admin/v1/promotion/promotions", body: promotions },
      { path: "/api/admin/v1/promotion/templates", body: templates },
    );
    renderPage(<PromotionsPage />);
    const row = (await screen.findByText("Ship free")).closest("tr")!;
    fireEvent.click(within(row).getByRole("button", { name: /编\s*辑/ }));
    const promotion = await lastDialog();
    expect(await within(promotion).findByText("包邮门槛（¥，按优惠后的商品金额）")).toBeTruthy();
    expect(promotion.textContent).not.toContain("$");
    fireEvent.click(within(promotion).getByRole("button", { name: /取\s*消|Cancel/ }));

    fireEvent.click(screen.getByRole("tab", { name: "券模板与发券" }));
    fireEvent.click(await screen.findByRole("button", { name: "新建券模板" }));
    expect(await screen.findByText("门槛（¥，空为无门槛）")).toBeTruthy();
    expect((await lastDialog()).textContent).not.toContain("$");
  });

  it("编辑草稿包邮活动，保存失败提示", async () => {
    serve(
      { method: "PUT", path: "/api/admin/v1/promotion/promotions/6", status: 400, body: { code: "PROMO_BUDGET_REQUIRED", message: "A budget is required for platform-funded offers." } },
      { path: "/api/admin/v1/promotion/promotions", body: promotions },
    );
    renderPage(<PromotionsPage />);
    const row = (await screen.findByText("Ship free")).closest("tr")!;
    fireEvent.click(within(row).getByRole("button", { name: /编\s*辑/ }));
    const dialog = await lastDialog();
    expect((within(dialog).getByLabelText("包邮门槛") as HTMLInputElement).value).toBe("35.00");
    fireEvent.click(within(dialog).getByRole("button", { name: /确\s*定|OK/ }));
    expect(await screen.findByText("A budget is required for platform-funded offers.")).toBeTruthy();
  });
});

describe("券模板", () => {
  const limited = { ...templates.items[0], id: "12", name: "Limited", purpose: "COMPENSATION", termsVersion: "v3", status: "PAUSED", scope: { productIds: ["77"], categoryIds: [], offerIds: ["5"], includeServices: false } };
  const openEditor = async () => {
    serve(
      { method: "PUT", path: "/api/admin/v1/promotion/templates/12", body: { id: "12" } },
      { path: "/api/admin/v1/offers", body: { items: [{ offerId: "1", productId: "77", title: "Ceramic Mug" }], total: 1, page: 1, size: 20 } },
      { path: "/api/admin/v1/promotion/templates", body: { ...templates, items: [limited], total: 1 } },
    );
    renderPage(<PromotionsPage />);
    fireEvent.click(await screen.findByRole("tab", { name: "券模板与发券" }));
    const row = (await screen.findByText("Limited")).closest("tr")!;
    expect(within(row).getByText("1 个商品、1 个规格")).toBeTruthy();
    fireEvent.click(within(row).getByRole("button", { name: /编\s*辑/ }));
    return lastDialog();
  };
  const submit = async (dialog: HTMLElement) => {
    fireEvent.click(within(dialog).getByRole("button", { name: /确\s*定|OK/ }));
    await waitFor(() => expect(calls.some((c) => c.method === "PUT")).toBe(true));
    return calls.find((c) => c.method === "PUT")!.body as Record<string, unknown>;
  };

  it("编辑限定商品的券：显示原范围，直接保存不改范围、用途与规则版本", async () => {
    const dialog = await openEditor();
    expect(await within(dialog).findByText("Ceramic Mug")).toBeTruthy();
    expect(await submit(dialog)).toMatchObject({ purpose: "COMPENSATION", termsVersion: "v3", scope: { productIds: ["77"], offerIds: ["5"] } });
  });

  it("编辑限定商品的券：选全场通用才清空范围", async () => {
    const dialog = await openEditor();
    fireEvent.click(within(dialog).getByLabelText("全场通用"));
    expect((await submit(dialog)).scope).toBeUndefined();
  });

  it("新建券选了指定商品但没选任何商品时不能保存", async () => {
    serve({ path: "/api/admin/v1/promotion/templates", body: templates });
    renderPage(<PromotionsPage />);
    fireEvent.click(await screen.findByRole("tab", { name: "券模板与发券" }));
    fireEvent.click(await screen.findByRole("button", { name: "新建券模板" }));
    const dialog = await lastDialog();
    fireEvent.change(within(dialog).getByLabelText("券名称"), { target: { value: "X" } });
    fireEvent.click(within(dialog).getByLabelText("指定商品或类目"));
    fireEvent.click(within(dialog).getByRole("button", { name: /确\s*定|OK/ }));
    expect(await within(dialog).findByText("请至少选择一个商品、类目或标签")).toBeTruthy();
    expect(calls.some((c) => c.method === "POST")).toBe(false);
  });

  it("列表、新建运费券、暂停、打开发券与优惠码", async () => {
    serve(
      { method: "POST", path: "/api/admin/v1/promotion/templates/9/status", status: 204 },
      { method: "POST", path: "/api/admin/v1/promotion/templates", body: { id: "11" } },
      { path: "/api/admin/v1/promotion/codes", body: { items: [], total: 0, page: 1, size: 50 } },
      { path: "/api/admin/v1/promotion/templates", body: templates },
    );
    // 新建入口移到页头（卡片 extra），从营销中心页切到券模板页签再新建
    renderPage(<PromotionsPage />);
    fireEvent.click(await screen.findByRole("tab", { name: "券模板与发券" }));
    expect(await screen.findByText("$5 off")).toBeTruthy();
    expect(screen.getByText("赔付券")).toBeTruthy();
    expect(screen.getByText("新人")).toBeTruthy();
    expect(screen.getByText("$15.00 / $500.00")).toBeTruthy();

    const row = screen.getByText("$5 off").closest("tr")!;
    fireEvent.click(within(row).getByRole("button", { name: /暂\s*停/ }));
    fireEvent.click(await screen.findByRole("button", { name: /确\s*定|OK/ }));
    await waitFor(() => expect(calls.some((c) => c.path.endsWith("/templates/9/status"))).toBe(true));

    fireEvent.click(screen.getByRole("button", { name: "新建券模板" }));
    let dialog = await lastDialog();
    fireEvent.change(within(dialog).getByLabelText("券名称"), { target: { value: "Ship" } });
    await pick("券类型", "运费券", dialog);
    fireEvent.change(within(dialog).getByLabelText("券预算"), { target: { value: "100" } });
    fireEvent.click(within(dialog).getByRole("button", { name: /确\s*定|OK/ }));
    await waitFor(() => expect(calls.some((c) => c.method === "POST" && c.path.endsWith("/promotion/templates"))).toBe(true));
    expect(calls.find((c) => c.method === "POST" && c.path.endsWith("/promotion/templates"))!.body).toMatchObject({
      name: "Ship",
      type: "SHIPPING_OFF",
      validityType: "RELATIVE",
      validDays: 30,
    });

    fireEvent.click(within(row).getByRole("button", { name: /发\s*券/ }));
    dialog = await lastDialog();
    expect(within(dialog).getByLabelText("买家 ID")).toBeTruthy();

    const codeRow = screen.getByText("Code 10%").closest("tr")!;
    fireEvent.click(within(codeRow).getByRole("button", { name: /编\s*辑/ }));
    dialog = await lastDialog();
    expect((within(dialog).getByLabelText("百分比") as HTMLInputElement).value).toBe("10");
    fireEvent.click(within(codeRow).getByRole("button", { name: "优惠码" }));
    expect(await screen.findByText("优惠码：Code 10%")).toBeTruthy();
  });

  it("发券：单张补发与批量", async () => {
    serve({ method: "POST", path: "/api/admin/v1/promotion/issues", body: { batchNo: "ISS-1", planned: 1, issued: 1, skipped: 0, status: "DONE" } });
    const onClose = vi.fn();
    renderPage(<IssueModal template={templates.items[0]} onClose={onClose} />);
    const dialog = await lastDialog();
    fireEvent.change(within(dialog).getByLabelText("买家 ID"), { target: { value: "42" } });
    fireEvent.change(within(dialog).getByLabelText("工单号"), { target: { value: "CASE1" } });
    fireEvent.click(within(dialog).getByRole("button", { name: /确\s*定|OK/ }));
    await waitFor(() => expect(onClose).toHaveBeenCalled());
    expect(calls[0].body).toMatchObject({ templateId: "9", buyerId: "42", caseNo: "CASE1" });
    expect((calls[0].body as Record<string, unknown>).buyerIds).toBeUndefined();
    cleanup();
    calls.length = 0;
    serve({ method: "POST", path: "/api/admin/v1/promotion/issues", status: 400, body: { code: "PROMO_NOT_CLAIMABLE", message: "Activate the coupon before issuing it." } });
    renderPage(<IssueModal template={templates.items[0]} onClose={onClose} />);
    const d2 = await lastDialog();
    fireEvent.change(within(d2).getByLabelText("买家 ID"), { target: { value: "1, 2\n3" } });
    fireEvent.click(within(d2).getByRole("button", { name: /确\s*定|OK/ }));
    expect(await screen.findByText("Activate the coupon before issuing it.")).toBeTruthy();
    expect(calls[0].body).toMatchObject({ buyerIds: ["1", "2", "3"] });
  });

  it("优惠码：通用码、一次性码批次下载、停用", async () => {
    serve(
      { method: "POST", path: "/api/admin/v1/promotion/codes/4/disable", status: 204 },
      { method: "POST", path: "/api/admin/v1/promotion/codes", body: { batchNo: "C1", count: 1, downloadUrl: "/api/admin/v1/promotion/code-batches/C1/codes.csv" } },
      {
        path: "/api/admin/v1/promotion/codes",
        body: { items: [{ id: "4", templateId: "10", code: "WELCOME10", kind: "PUBLIC", redeemedCount: 3, maxRedemptions: 1000, status: "ACTIVE" }], total: 1, page: 1, size: 50 },
      },
    );
    renderPage(<CodesModal template={templates.items[1]} onClose={() => undefined} />);
    expect(await screen.findByText("WELCOME10")).toBeTruthy();
    expect(screen.getByText("3 / 1000")).toBeTruthy();
    expect(screen.getByText("可用")).toBeTruthy(); // 码状态走字典（变更 iteration-5 #758）
    expect(screen.queryByText("ACTIVE")).toBeNull();
    fireEvent.change(screen.getByLabelText("码面"), { target: { value: "save10" } });
    fireEvent.change(screen.getByLabelText("码预算"), { target: { value: "50" } });
    fireEvent.click(screen.getByRole("button", { name: /生\s*成/ }));
    expect(await screen.findByRole("link", { name: "下载 CSV" })).toBeTruthy();
    expect(calls.find((c) => c.method === "POST" && c.path.endsWith("/promotion/codes"))!.body).toMatchObject({
      kind: "PUBLIC",
      publicCode: "save10",
      maxRedemptions: 1000,
      budget: m("50"),
      templateId: "10",
    });
    fireEvent.click(screen.getByRole("button", { name: /停\s*用/ }));
    await waitFor(() => expect(calls.some((c) => c.path.endsWith("/codes/4/disable"))).toBe(true));
    fireEvent.click(screen.getByLabelText("一次性码"));
    expect(await screen.findByLabelText("数量")).toBeTruthy();
  });
});

describe("券查询", () => {
  it("按买家查询并作废可用券", async () => {
    serve(
      { method: "POST", path: "/api/admin/v1/promotion/coupons/3/void", status: 204 },
      {
        path: "/api/admin/v1/promotion/coupons",
        body: {
          items: [
            { couponId: "3", templateId: "9", name: "$5 off", type: "AMOUNT_OFF", purpose: "MARKETING", source: "CLAIM", faceValue: m("5.00"), validTo: "2026-12-31T08:00:00Z", status: "AVAILABLE" },
            { couponId: "4", templateId: "9", name: "$5 off used", type: "AMOUNT_OFF", purpose: "MARKETING", source: "COMPENSATION", faceValue: m("5.00"), status: "USED", usedOrderNo: "P1" },
          ],
          total: 2,
          page: 1,
          size: 20,
        },
      },
    );
    renderPage(<CouponsTab />);
    fireEvent.change(screen.getByLabelText("买家 ID 查询"), { target: { value: "42" } });
    fireEvent.click(screen.getByRole("button", { name: /查\s*询/ }));
    expect(await screen.findByText("$5 off used")).toBeTruthy();
    expect(calls[0].path).toContain("buyerId=42");
    // 券来源走字典（变更 iteration-5 #758）
    expect(screen.getByText("买家领取")).toBeTruthy();
    expect(screen.getByText("客服赔付")).toBeTruthy();
    expect(screen.queryByText("CLAIM")).toBeNull();
    expect(screen.getAllByRole("button", { name: /作\s*废/ })).toHaveLength(1);
    fireEvent.click(screen.getByRole("button", { name: /作\s*废/ }));
    fireEvent.click(await screen.findByRole("button", { name: /确\s*定|OK/ }));
    await waitFor(() => expect(calls.some((c) => c.path.endsWith("/coupons/3/void"))).toBe(true));
  });
});
