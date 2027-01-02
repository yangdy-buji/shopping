import { fireEvent, screen, waitFor, within } from "@testing-library/react";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { calls, lastCall, lastDialog, pick, renderPage, serve, session } from "../test-utils";
import { AftersaleDetailPage } from "./AftersaleDetailPage";
import { AftersalesPage } from "./AftersalesPage";
import { DeliveriesPage } from "./DeliveriesPage";
import { OrderPage } from "./OrderPage";
import { OrdersPage } from "./OrdersPage";
import { percent, SettlementPage } from "./SettlementPage";

const api = "/api/seller/v1";
const usd = (amount: string) => ({ amount, currency: "USD" });
const type = (label: string | RegExp, value: string, root: HTMLElement = document.body) => fireEvent.change(within(root).getByLabelText(label), { target: { value } });

beforeEach(() => {
  calls.length = 0;
});
afterEach(() => {
  vi.unstubAllGlobals();
});

describe("订单与发货", () => {
  const order = {
    orderNo: "S1",
    status: "WAIT_SHIP",
    cancelRequested: false,
    receiver: { name: "Bo", phone: "415", line1: "9 Oak", city: "Reno", state: "NV", zip: "89501", masked: false },
    lines: [{ itemId: "1", title: "Mug", quantity: "2", unitPrice: usd("20.00"), payAmount: usd("40.00"), refundedQuantity: "0" }],
    amounts: { items: usd("40.00"), paid: usd("45.00") },
    deliveries: [{ deliveryNo: "D1", status: "PENDING_SELLER_SHIP", addressVersion: 4, items: [{ itemId: "1", quantity: "2", shippedQuantity: "0" }] }],
    packages: [{ packageNo: "P1", deliveryNo: "D1", carrierCode: "UPS", trackingNo: "1Z0" }],
  };
  const carriers = { path: `${api}/carriers`, body: [{ carrierCode: "UPS", name: "UPS" }, { carrierCode: "OTHER", name: "Other", nameAndUrlRequired: true }] };

  it("订单、发货单列表能点进订单", async () => {
    serve(session(), { path: `${api}/orders`, body: { items: [{ orderNo: "S1", status: "WAIT_SHIP", itemSummary: "Mug x2", buyer: "user#5678", payAmount: usd("45.00") }], total: 1 } }, { path: `${api}/deliveries?tab=OVERDUE`, body: { items: [{ deliveryNo: "D1", orderNo: "S1", status: "PENDING_SELLER_SHIP", addressChanged: true }], total: 1 } });
    const { unmount } = renderPage(<OrdersPage />, "/orders");
    expect((await screen.findByRole("link", { name: "S1" })).getAttribute("href")).toBe("/orders/S1");
    expect(screen.getByText("用户 5678")).toBeTruthy();
    unmount();
    renderPage(<DeliveriesPage />, "/deliveries?tab=OVERDUE");
    expect(await screen.findByText("买家改过地址")).toBeTruthy();
    expect(screen.getByRole("link", { name: "去发货" })).toBeTruthy();
  });

  it("填运单号发货：带地址版本与本包裹件数", async () => {
    serve(session(), carriers, { path: `${api}/orders/S1`, body: order }, { method: "POST", path: `${api}/deliveries/D1/ship`, body: {} }, { method: "PUT", path: `${api}/packages/P1/tracking`, status: 204 });
    renderPage(<OrderPage />, "/orders/S1", {}, "/orders/:orderNo");
    fireEvent.click(await screen.findByRole("button", { name: "填运单号发货" }));
    const d = await lastDialog();
    await pick("快递公司", "UPS", d);
    type("运单号", " 1Z999 ", d);
    type("Mug", "1", d);
    fireEvent.click(within(d).getByRole("button", { name: "确认发货" }));
    await waitFor(() =>
      expect(lastCall("POST", "/deliveries/D1/ship")?.body).toEqual({ addressVersion: 4, packages: [{ carrierCode: "UPS", trackingNo: "1Z999", items: [{ itemId: "1", quantity: "1" }] }] }),
    );
  });

  it("改运单号；缺货退款要填件数", async () => {
    serve(session(), carriers, { path: `${api}/orders/S1`, body: order }, { method: "PUT", path: `${api}/packages/P1/tracking`, status: 204 }, { method: "POST", path: `${api}/aftersales/refunds`, body: {} });
    renderPage(<OrderPage />, "/orders/S1", {}, "/orders/:orderNo");
    fireEvent.click(await screen.findByRole("button", { name: "改运单号" }));
    let d = await lastDialog();
    type("运单号", "1Z1", d);
    fireEvent.click(within(d).getByRole("button", { name: /保\s*存/ }));
    await waitFor(() => expect(lastCall("PUT", "/packages/P1/tracking")?.body).toEqual({ carrierCode: "UPS", trackingNo: "1Z1" }));
    fireEvent.click(screen.getByRole("button", { name: "缺货退款" }));
    d = await lastDialog();
    fireEvent.click(within(d).getByRole("button", { name: "确认退款" }));
    expect(await within(d).findByText("请填写要退的件数")).toBeTruthy();
    type("Mug", "2", d);
    fireEvent.click(await within(d).findByRole("button", { name: /确认退款/ }));
    await waitFor(() => expect(lastCall("POST", "/aftersales/refunds")?.body).toEqual({ orderNo: "S1", items: [{ itemId: "1", quantity: "2" }], reasonCode: "OUT_OF_STOCK" }));
  });

  it.each([
    ["直辖市不重复", "上海市", "上海市", "浦东新区", "上海市 浦东新区 测试路 1 号"],
    ["普通省市", "浙江省", "杭州市", "余杭区", "浙江省 杭州市 余杭区 测试路 1 号"],
  ])("中国站地址从省写到街道：%s", async (_, state, city, district, shown) => {
    serve(session({ siteCountry: "CN" }), carriers, { path: `${api}/orders/S1`, body: { ...order, receiver: { name: "王", phone: "138", line1: "测试路 1 号", district, city, state, masked: false } } });
    renderPage(<OrderPage />, "/orders/S1", {}, "/orders/:orderNo");
    expect(await screen.findByText(shown)).toBeTruthy();
  });

  it("暂停的发货单不能发；仓库角色看不到退款", async () => {
    serve(session({ permissions: ["seller:order:read", "seller:order:ship"] }), carriers, { path: `${api}/orders/S1`, body: { ...order, cancelRequested: true, deliveries: [{ ...order.deliveries[0], onHold: true }] } });
    renderPage(<OrderPage />, "/orders/S1", {}, "/orders/:orderNo");
    expect(await screen.findByText("买家申请取消订单，先不要发货")).toBeTruthy();
    expect(await screen.findByRole("button", { name: "填运单号发货" })).toHaveProperty("disabled", true);
    expect(screen.queryByRole("button", { name: "缺货退款" })).toBeNull();
  });
});

describe("售后", () => {
  const detail = (over: Record<string, unknown> = {}, summary: Record<string, unknown> = {}) => ({
    summary: { aftersaleNo: "AS1", orderNo: "S1", type: "RETURN_REFUND", status: "WAIT_SELLER_AUDIT", reasonCode: "DEFECTIVE", deadline: "2026-12-30T10:00:00Z", applyAmount: usd("20.00"), ...summary },
    responsibility: "SELLER",
    description: "Broken",
    items: [{ itemId: "1", title: "Mug", quantity: "1", maxRefundable: usd("20.00"), applyAmount: usd("20.00"), approvedAmount: usd("20.00") }],
    timeline: [{ actor: "BUYER", action: "APPLY", content: "Broken", at: "2026-12-29T10:00:00Z", proposedAmount: usd("20.00") }],
    actions: ["APPROVE", "REJECT", "NEGOTIATE"],
    ...over,
  });
  const page = () => renderPage(<AftersaleDetailPage />, "/aftersales/AS1", {}, "/aftersales/:no");

  it("列表按待处理、待验收分页签", async () => {
    serve(session(), { path: `${api}/aftersales?queue=WAIT_INSPECT`, body: { items: [{ aftersaleNo: "AS1", type: "RETURN_REFUND", status: "WAIT_SELLER_RECEIVE" }], total: 1 } }, { path: `${api}/aftersales?status=WAIT_SELLER_AUDIT`, body: { items: [], total: 0 } });
    renderPage(<AftersalesPage />, "/aftersales");
    fireEvent.click(await screen.findByRole("tab", { name: "待验收" }));
    expect(await screen.findByRole("link", { name: "AS1" })).toBeTruthy();
  });

  it("同意前先试算，超过上限不提交；改低后提交并带退货方式", async () => {
    serve(session(), { path: `${api}/aftersales/AS1`, body: detail() }, { method: "POST", path: `${api}/aftersales/AS1/refund-preview`, body: { valid: false, freightBalance: usd("5.00") } }, { method: "POST", path: `${api}/aftersales/AS1/approve`, body: {} });
    page();
    fireEvent.click(await screen.findByRole("button", { name: /同\s*意/ }));
    const d = await lastDialog();
    type("Mug", "25.00", d);
    fireEvent.click(within(d).getByRole("button", { name: "确认同意" }));
    expect(await within(d).findByText(/运费最多还能退 US\$5.00/)).toBeTruthy();
    expect(lastCall("POST", "/aftersales/AS1/approve")).toBeUndefined();
    serve(session(), { path: `${api}/aftersales/AS1`, body: detail() }, { method: "POST", path: `${api}/aftersales/AS1/refund-preview`, body: { valid: true } }, { method: "POST", path: `${api}/aftersales/AS1/approve`, body: {} });
    type("Mug", "15.00", d);
    fireEvent.click(await within(d).findByRole("button", { name: /确认同意/ }));
    await waitFor(() => expect(lastCall("POST", "/aftersales/AS1/approve")?.body).toEqual({ items: [{ itemId: "1", amount: usd("15.00") }], returnMethod: "BUYER_SELF" }));
  });

  it("拒绝与留言", async () => {
    serve(session(), { path: `${api}/aftersales/AS1`, body: detail() }, { method: "POST", path: `${api}/aftersales/AS1`, body: {} });
    page();
    fireEvent.click(await screen.findByRole("button", { name: /拒\s*绝/ }));
    let d = await lastDialog();
    type("拒绝理由", "No proof", d);
    fireEvent.click(within(d).getByRole("button", { name: "确认拒绝" }));
    await waitFor(() => expect(lastCall("POST", "/aftersales/AS1/reject")?.body).toEqual({ reason: "No proof" }));
    fireEvent.click(screen.getByRole("button", { name: "给买家留言" }));
    d = await lastDialog();
    type("留言", "Half?", d);
    type("提出新的退款金额（选填）", "10", d);
    fireEvent.click(within(d).getByRole("button", { name: /发\s*送/ }));
    await waitFor(() => expect(lastCall("POST", "/aftersales/AS1/negotiate")?.body).toEqual({ message: "Half?", proposedAmount: usd("10") }));
  });

  it("验收：完好的放回库存；只传调低过的金额；寄错的不退款", async () => {
    serve(
      session(),
      { path: `${api}/aftersales/AS1`, body: detail({ actions: ["INSPECT"], returnShipment: { method: "BUYER_SELF", carrierCode: "UPS", trackingNo: "1Z", signedAt: "2026-12-29T10:00:00Z" } }, { status: "WAIT_SELLER_RECEIVE" }) },
      { method: "POST", path: `${api}/aftersales/AS1/inspect`, body: {} },
    );
    page();
    fireEvent.click(await screen.findByRole("button", { name: "验收退货" }));
    let d = await lastDialog();
    fireEvent.click(within(d).getByLabelText("完好，可再次销售"));
    await within(d).findByText("放回可售库存");
    fireEvent.click(within(d).getByRole("button", { name: "提交验收结果" }));
    await waitFor(() => expect(lastCall("POST", "/aftersales/AS1/inspect")?.body).toEqual({ result: "RESELLABLE", restockItemIds: ["1"], amounts: [] }));
    fireEvent.click(screen.getByRole("button", { name: "验收退货" }));
    d = await lastDialog();
    fireEvent.click(within(d).getByLabelText("寄回的不是原物"));
    await within(d).findByText("这次不会退款，买家可以申请平台介入");
    type("说明", "Other mug", d);
    fireEvent.click(within(d).getByRole("button", { name: "提交验收结果" }));
    await waitFor(() => expect(lastCall("POST", "/aftersales/AS1/inspect")?.body).toEqual({ result: "MISMATCH", remark: "Other mug", restockItemIds: [], amounts: [] }));
  });
});

describe("货款与账单", () => {
  it("汇总、明细、账单明细、暂停的订单", async () => {
    serve(
      session(),
      { path: `${api}/settlement/balance`, body: { pending: usd("36.00") } },
      { path: `${api}/settlement/entries`, body: { items: [{ entryNo: "E1", orderNo: "S1", type: "SALE", income: usd("40.00"), commission: usd("4.00"), amount: usd("36.00"), commissionRate: "0.1", status: "PENDING" }], total: 1 } },
      { path: `${api}/settlement/bills`, body: { items: [{ billNo: "B1", periodStart: "2026-12-01", periodEnd: "2026-12-31", netAmount: usd("36.00"), status: "PAID", paidOn: "2027-01-05", payReference: "T9" }], total: 1 } },
      { path: `${api}/settlement/holds`, body: [{ type: "AFTERSALE", refNo: "AS1", orderNo: "S1", amount: usd("36.00") }] },
    );
    renderPage(<SettlementPage />, "/settlement");
    expect(await screen.findByText("10%")).toBeTruthy();
    fireEvent.click(screen.getByRole("tab", { name: "月度账单" }));
    fireEvent.click(await screen.findByRole("button", { name: "查看明细" }));
    await waitFor(() => expect(calls.some((c) => c.path.includes("billNo=B1"))).toBe(true));
    fireEvent.click(screen.getByRole("tab", { name: "暂停结算的订单" }));
    expect((await screen.findByRole("link", { name: "售后处理中" })).getAttribute("href")).toBe("/aftersales/AS1");
  });

  const account = (status: string, available = true) => ({ path: `${api}/settlement/payout-account`, body: { available, status } });

  it("没有收款账户时店长可去开通，每次点击现取链接", async () => {
    const assign = vi.fn();
    vi.stubGlobal("location", { ...window.location, assign });
    serve(session(), account("NONE"), { method: "POST", path: `${api}/settlement/payout-account/onboarding`, body: { url: "https://connect.stripe.com/x" } });
    renderPage(<SettlementPage />, "/settlement");
    fireEvent.click(await screen.findByRole("button", { name: "去开通" }));
    await waitFor(() => expect(assign).toHaveBeenCalledWith("https://connect.stripe.com/x"));
  });

  it("没有资料权限的员工只看状态，提示请店长处理", async () => {
    serve(session({ permissions: ["seller:settlement"] }), account("ONBOARDING"));
    renderPage(<SettlementPage />, "/settlement");
    expect(await screen.findByText(/请店长处理/)).toBeTruthy();
    expect(screen.queryByRole("button", { name: "继续填写" })).toBeNull();
  });

  it("线下打款的站点不显示收款账户", async () => {
    serve(session(), account("NONE", false));
    renderPage(<SettlementPage />, "/settlement");
    await waitFor(() => expect(calls.some((c) => c.path.endsWith("/payout-account"))).toBe(true));
    expect(screen.queryByText("还没有收款账户")).toBeNull();
  });

  it("扣点显示成百分比", () => {
    expect(percent("0.055")).toBe("5.5%");
    expect(percent(null)).toBe("—");
  });
});
