import { cleanup, fireEvent, screen, waitFor, within } from "@testing-library/react";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { calls, renderPage, serve } from "../../test-utils";
import { ApprovalsPanel } from "./ApprovalsPanel";
import { GuardrailsPanel } from "./GuardrailsPanel";
import { OfferPricePanel } from "./OfferPricePanel";
import { PricesPage } from "./PricesPage";
import { money, time, toIso } from "./priceApi";

const usd = (amount: string) => ({ amount, currency: "USD" });
const P = "/api/admin/v1/prices";

const overview = {
  offerId: "101",
  productId: "9001",
  priceVersion: "3",
  effective: {
    unitPrice: usd("50.00"),
    regularPrice: usd("120.00"),
    source: "SALE",
    priceVersion: "3",
    strikePrice: usd("159.99"),
    strikeType: "MSRP",
    saleEndsAt: "2026-11-12T08:00:00Z",
  },
  lines: [
    { priceId: "1", type: "REGULAR", amount: usd("120.00"), startAt: "2026-11-10T08:00:00Z", status: "ACTIVE", createdBy: "1" },
    { priceId: "2", type: "SALE", amount: usd("50.00"), startAt: "2026-11-11T08:00:00Z", endAt: "2026-11-12T08:00:00Z", status: "ACTIVE", createdBy: "1" },
    { priceId: "3", type: "MSRP", amount: usd("159.99"), status: "ACTIVE", msrpVerifyStatus: "PENDING", evidenceRef: "s3://e.pdf", createdBy: "1" },
  ],
  reference: { wasPrice: usd("120.00"), wasDays: 30, saleDays90: 2, wasEligible: true },
};

const logs = {
  items: [{ id: "9", priceType: "REGULAR", oldAmount: usd("100.00"), newAmount: usd("120.00"), effectiveAt: "2026-11-10T08:00:00Z", source: "FORM", operatorId: "1", operatorName: "Alice Ops", reason: "test", priceVersion: "3" },
    { id: "10", priceType: "SALE", oldAmount: usd("90.00"), newAmount: usd("120.00"), effectiveAt: "2026-11-11T08:00:00Z", source: "SCHEDULE", operatorId: "0", operatorName: null, reason: "sale ended", priceVersion: "4" },
    { id: "11", priceType: "REGULAR", oldAmount: usd("120.00"), newAmount: usd("110.00"), effectiveAt: "2026-11-12T08:00:00Z", source: "AGENT", operatorId: "2126491520279916545", operatorName: null, reason: "gone", priceVersion: "5" },
  ],
  total: 1,
  page: 1,
  size: 20,
};

const evidence = {
  offerId: "101",
  strikePrice: usd("159.99"),
  strikeType: "MSRP",
  reference: {},
  msrp: [],
  daily: [{ bizDate: "2026-11-10", effectivePrice: usd("119.50"), regularPrice: usd("120.00"), onSale: false, onShelf: true, unitsSold: "0" }],
};

const HINT = { code: "BELOW_CARD_MINIMUM", message: "低于 $0.50 的价格，买家单独购买时无法用银行卡支付，建议不低于 $0.50。" };

function result(status: string, hits: string[] = [], hints: { code: string; message: string }[] = []) {
  return { requestId: "rid-1", items: [{ offerId: "101", type: "REGULAR", status, hits, message: "", changeRequestId: "77", hints }] };
}

function serveOffer(...extra: Parameters<typeof serve>) {
  serve(
    ...extra,
    { path: `${P}/offers/101/logs`, body: logs },
    { path: `${P}/offers/101/strike-evidence`, body: evidence },
    { path: `${P}/offers/101`, body: overview },
  );
}

async function search() {
  fireEvent.change(screen.getByLabelText("offerId"), { target: { value: "101" } });
  fireEvent.click(screen.getByRole("button", { name: /查\s*询/ }));
  expect(await screen.findByText("offer 101（产品 9001）")).toBeTruthy();
}

describe("价格管理", () => {
  beforeEach(() => {
    calls.length = 0;
  });
  afterEach(() => {
    cleanup();
    vi.unstubAllGlobals();
  });

  it("页面包含三个页签", async () => {
    serve({ path: `${P}/approvals`, body: { items: [], total: 0, page: 1, size: 20 } });
    renderPage(<PricesPage />);
    expect(screen.getByText("商品价格")).toBeTruthy();
    expect(screen.getByText("待审批")).toBeTruthy();
    expect(screen.getByText("护栏设置")).toBeTruthy();
  });

  it("查询 offer：有效价、划线价、价格行、改价日志与划线价证据", async () => {
    serveOffer();
    renderPage(<OfferPricePanel />);
    await search();
    expect(screen.getAllByText("$50.00").length).toBeGreaterThan(0);
    expect(screen.getAllByText("$159.99").length).toBeGreaterThan(0);
    expect(screen.getAllByText("MSRP").length).toBeGreaterThan(0);
    expect(screen.getByText("可展示")).toBeTruthy();
    expect(screen.getByText("待核验")).toBeTruthy();
    expect(await screen.findByText("$100.00")).toBeTruthy();
    // 改价来源与系统原因走字典，运营填写的原因原样显示（变更 iteration-5 #758）
    expect(screen.getByText("后台表单")).toBeTruthy();
    expect(screen.getByText("定时生效")).toBeTruthy();
    expect(screen.getAllByText("限时价结束").length).toBeGreaterThan(0);
    expect(screen.getByText("test")).toBeTruthy();
    expect(screen.queryByText("SCHEDULE")).toBeNull();
    // 操作人显示姓名，系统操作显示“系统”，账号已不存在时退回 id（变更 iteration-5 #793）
    expect(screen.getByText("Alice Ops")).toBeTruthy();
    expect(screen.getByText("系统")).toBeTruthy();
    expect(screen.getByText("2126491520279916545")).toBeTruthy();

    fireEvent.click(screen.getByRole("button", { name: "划线价证据" }));
    expect(await screen.findByText("2026-11-10")).toBeTruthy();
    expect(screen.getByText("$119.50")).toBeTruthy();
  });

  it("从商品列表的“价格”链接进入：按 URL 的 offerId 直接查询（变更 iteration-5 #777）", async () => {
    serveOffer();
    renderPage(<OfferPricePanel />, "/prices?offerId=101");
    expect(await screen.findByText("offer 101（产品 9001）")).toBeTruthy();
    expect((screen.getByLabelText("offerId") as HTMLInputElement).value).toBe("101");
  });

  it("改价触发护栏：先提示二次确认，确认后生效", async () => {
    serveOffer(
      { method: "POST", path: `${P}/changes/rid-1/confirm`, body: result("APPLIED") },
      { method: "POST", path: `${P}/changes`, body: result("NEED_CONFIRM", ["DROP_OVER_LIMIT"]) },
    );
    renderPage(<OfferPricePanel />);
    await search();
    const form = screen.getByRole("form", { name: "改价" });
    fireEvent.change(within(form).getByLabelText("标准售价"), { target: { value: "19.99" } });
    fireEvent.click(within(form).getByRole("button", { name: /改\s*价/ }));
    expect(await screen.findByText(/降幅超限/)).toBeTruthy();
    const body = calls.find((c) => c.method === "POST" && c.path === `${P}/changes`)!.body as {
      requestId: string;
      items: { offerId: string; type: string; amount: { amount: string } }[];
    };
    expect(body.requestId).toBeTruthy();
    expect(body.items[0]).toMatchObject({ offerId: "101", type: "REGULAR", amount: { amount: "19.99", currency: "USD" } });

    fireEvent.click(screen.getByRole("button", { name: "确认改价" }));
    await waitFor(() => expect(calls.some((c) => c.path === `${P}/changes/rid-1/confirm`)).toBe(true));
    expect(await screen.findByText("已生效")).toBeTruthy();
  });

  it("低于 $0.50 的设价：照常生效并给不拦截的提示；待确认时在确认条里显示（变更 iteration-5 #782）", async () => {
    serveOffer(
      { method: "POST", path: `${P}/changes/rid-1/confirm`, body: result("APPLIED", [], [HINT]) },
      { method: "POST", path: `${P}/changes`, body: result("APPLIED", [], [HINT]) },
    );
    renderPage(<OfferPricePanel />);
    await search();
    const form = screen.getByRole("form", { name: "改价" });
    fireEvent.change(within(form).getByLabelText("标准售价"), { target: { value: "0.30" } });
    fireEvent.click(within(form).getByRole("button", { name: /改\s*价/ }));
    expect(await screen.findByText("已生效")).toBeTruthy();
    expect(await screen.findByText(HINT.message)).toBeTruthy();
    expect(screen.queryByRole("button", { name: "确认改价" })).toBeNull();

    cleanup();
    serveOffer({ method: "POST", path: `${P}/changes`, body: result("NEED_CONFIRM", ["BELOW_COST"], [HINT]) });
    renderPage(<OfferPricePanel />);
    await search();
    const again = screen.getByRole("form", { name: "改价" });
    fireEvent.change(within(again).getByLabelText("标准售价"), { target: { value: "0.30" } });
    fireEvent.click(within(again).getByRole("button", { name: /改\s*价/ }));
    expect(await screen.findByRole("button", { name: "确认改价" })).toBeTruthy();
    expect(screen.getByText(HINT.message)).toBeTruthy();
  });

  it("限时价排期与待审批、被拦截的提示", async () => {
    serveOffer({ method: "POST", path: `${P}/changes`, body: result("PENDING_APPROVAL", ["RISE_OVER_LIMIT"]) });
    renderPage(<OfferPricePanel />);
    await search();
    const form = screen.getByRole("form", { name: "限时价" });
    fireEvent.change(within(form).getByLabelText("限时价"), { target: { value: "50.00" } });
    fireEvent.change(within(form).getByLabelText("开始"), { target: { value: "2026-11-11T00:00" } });
    fireEvent.change(within(form).getByLabelText("结束"), { target: { value: "2026-11-12T00:00" } });
    fireEvent.click(within(form).getByRole("button", { name: "排期限时价" }));
    expect(await screen.findByText("触发价格护栏，已提交审批")).toBeTruthy();
    const body = calls.find((c) => c.method === "POST" && c.path === `${P}/changes`)!.body as {
      items: { type: string; startAt: string; endAt: string }[];
    };
    expect(body.items[0].type).toBe("SALE");
    expect(body.items[0].startAt).toBe(new Date("2026-11-11T00:00").toISOString());
    expect(body.items[0].endAt).toBe(new Date("2026-11-12T00:00").toISOString());
  });

  it("被护栏拦截时报错；接口错误显示后端文案", async () => {
    serveOffer({ method: "POST", path: `${P}/changes`, body: result("REJECTED", ["BELOW_MIN"]) });
    renderPage(<OfferPricePanel />);
    await search();
    const form = screen.getByRole("form", { name: "改价" });
    fireEvent.change(within(form).getByLabelText("标准售价"), { target: { value: "1.00" } });
    fireEvent.click(within(form).getByRole("button", { name: /改\s*价/ }));
    expect(await screen.findByText(/低于最低价/)).toBeTruthy();
  });

  it("改价接口失败时显示错误", async () => {
    serveOffer({ method: "POST", path: `${P}/changes`, status: 422, body: { code: "PRICE_SALE_OVERLAP", message: "This sale overlaps another sale of the same offer." } });
    renderPage(<OfferPricePanel />);
    await search();
    const form = screen.getByRole("form", { name: "改价" });
    fireEvent.change(within(form).getByLabelText("标准售价"), { target: { value: "1.00" } });
    fireEvent.click(within(form).getByRole("button", { name: /改\s*价/ }));
    expect(await screen.findByText("This sale overlaps another sale of the same offer.")).toBeTruthy();
  });

  it("MSRP 提交、核验通过、驳回，取消限时价", async () => {
    serveOffer(
      { method: "POST", path: `${P}/msrp/3/verify`, status: 204 },
      { method: "POST", path: `${P}/msrp`, status: 201, body: { priceId: "4" } },
      { method: "POST", path: `${P}/sales/2/cancel`, status: 204 },
    );
    renderPage(<OfferPricePanel />);
    await search();
    const form = screen.getByRole("form", { name: "MSRP" });
    fireEvent.change(within(form).getByLabelText("MSRP"), { target: { value: "159.99" } });
    fireEvent.change(within(form).getByLabelText("依据"), { target: { value: "s3://e.pdf" } });
    fireEvent.click(within(form).getByRole("button", { name: "提交 MSRP" }));
    expect(await screen.findByText("已提交，待核验")).toBeTruthy();
    expect(calls.find((c) => c.path === `${P}/msrp`)!.body).toEqual({ offerId: "101", amount: usd("159.99"), evidenceRef: "s3://e.pdf" });

    fireEvent.click(screen.getByRole("button", { name: "核验通过" }));
    expect(await screen.findByText("已核验")).toBeTruthy();
    expect(calls.find((c) => c.path === `${P}/msrp/3/verify`)!.body).toEqual({ approve: true });

    fireEvent.click(screen.getByRole("button", { name: /驳\s*回/ }));
    const dialog = await screen.findByRole("dialog");
    fireEvent.change(within(dialog).getByLabelText("驳回原因"), { target: { value: "no proof" } });
    fireEvent.click(within(dialog).getByRole("button", { name: /驳\s*回/ }));
    await waitFor(() => expect(calls.filter((c) => c.path === `${P}/msrp/3/verify`).length).toBe(2));
    expect(calls.filter((c) => c.path === `${P}/msrp/3/verify`)[1].body).toEqual({ approve: false, reason: "no proof" });

    fireEvent.click(screen.getByRole("button", { name: /取\s*消/ }));
    fireEvent.click(await screen.findByRole("button", { name: /OK|确\s*定/ }));
    await waitFor(() => expect(calls.some((c) => c.path === `${P}/sales/2/cancel`)).toBe(true));
  });

  it("查询失败显示错误", async () => {
    serve({ path: `${P}/offers/101`, status: 404, body: { code: "PRICE_OFFER_NOT_FOUND", message: "Offer not found." } });
    renderPage(<OfferPricePanel />);
    fireEvent.change(screen.getByLabelText("offerId"), { target: { value: "101" } });
    fireEvent.click(screen.getByRole("button", { name: /查\s*询/ }));
    expect(await screen.findByText("Offer not found.")).toBeTruthy();
  });

  it("待审批：通过与驳回（须填原因），失败显示后端文案", async () => {
    serve(
      { method: "POST", path: `${P}/approvals/77`, status: 204 },
      { method: "POST", path: `${P}/approvals/78`, status: 403, body: { code: "PRICE_SELF_APPROVAL", message: "You can't approve your own price change." } },
      {
        path: `${P}/approvals`,
        body: {
          items: [
            { id: "77", offerId: "101", priceType: "REGULAR", currentAmount: usd("100.00"), newAmount: usd("120.00"), hits: ["RISE_OVER_LIMIT"], source: "BATCH", operatorId: "1", reason: "Holiday", createdAt: "2026-11-10T08:00:00Z" },
            { id: "78", offerId: "102", priceType: "SALE", newAmount: usd("10.00"), hits: [], operatorId: "2" },
          ],
          total: 2,
          page: 1,
          size: 20,
        },
      },
    );
    renderPage(<ApprovalsPanel />);
    expect(await screen.findByText("涨幅超限")).toBeTruthy();
    expect(screen.getByText("批量改价")).toBeTruthy();
    expect(screen.getByText("Holiday")).toBeTruthy();
    const [first, second] = screen.getAllByRole("button", { name: /通\s*过/ });
    fireEvent.click(first);
    expect(await screen.findByText("已通过，价格已生效")).toBeTruthy();
    fireEvent.click(second);
    expect(await screen.findByText("You can't approve your own price change.")).toBeTruthy();

    fireEvent.click(screen.getAllByRole("button", { name: /驳\s*回/ })[0]);
    const dialog = await screen.findByRole("dialog");
    fireEvent.change(within(dialog).getByLabelText("驳回原因"), { target: { value: "too high" } });
    fireEvent.click(within(dialog).getByRole("button", { name: "确认驳回" }));
    await waitFor(() => expect(calls.filter((c) => c.path === `${P}/approvals/77`).length).toBe(2));
    expect(calls.filter((c) => c.path === `${P}/approvals/77`)[1].body).toEqual({ approve: false, reason: "too high" });
  });

  it("护栏：列表、新增（二次确认后保存）、编辑", async () => {
    serve(
      { method: "PUT", path: `${P}/guardrails`, status: 204 },
      {
        path: `${P}/guardrails`,
        body: [
          { id: "1", scope: "GLOBAL", scopeId: "0", maxDropPct: 30, requireApproval: false, updatedAt: "2026-11-10T08:00:00Z" },
          { id: "2", scope: "OFFER", scopeId: "101", minPrice: usd("10.00"), maxRisePct: 10, requireApproval: true },
        ],
      },
    );
    renderPage(<GuardrailsPanel />);
    expect(await screen.findByText("30%")).toBeTruthy();
    expect(screen.getByText("主管审批")).toBeTruthy();
    expect(screen.getByText("$10.00")).toBeTruthy();

    fireEvent.click(screen.getByRole("button", { name: "新增护栏" }));
    const dialog = await screen.findByRole("dialog");
    fireEvent.change(within(dialog).getByLabelText("范围 id（offerId 或类目 id）"), { target: { value: "102" } });
    fireEvent.change(within(dialog).getByLabelText("最低价"), { target: { value: "5.00" } });
    fireEvent.change(within(dialog).getByLabelText("单次最大降幅（%）"), { target: { value: "20" } });
    fireEvent.click(within(dialog).getByRole("checkbox"));
    fireEvent.click(within(dialog).getByRole("button", { name: /保\s*存/ }));
    fireEvent.click(await screen.findByRole("button", { name: /OK|确\s*定/ }));
    await waitFor(() => expect(calls.some((c) => c.method === "PUT")).toBe(true));
    expect(calls.find((c) => c.method === "PUT")!.body).toEqual({
      scope: "OFFER",
      scopeId: "102",
      minPrice: usd("5.00"),
      maxDropPct: 20,
      requireApproval: true,
    });
    expect(await screen.findByText("已保存")).toBeTruthy();

    fireEvent.click(screen.getAllByRole("button", { name: /编\s*辑/ })[0]);
    expect(await screen.findByText("编辑护栏")).toBeTruthy();
  });

  it("工具函数", () => {
    expect(money(undefined)).toBe("—");
    expect(money(usd("1.50"))).toBe("$1.50");
    expect(time(null)).toBe("—");
    expect(toIso("")).toBeUndefined();
  });
});
