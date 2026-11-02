import { cleanup, fireEvent, screen, waitFor, within } from "@testing-library/react";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { MENU, filterMenu } from "../../menu";
import { calls, lastDialog, pick, renderPage, serve } from "../../test-utils";
import { AftersalePage } from "./AftersalePage";
import { fmt, parseItems } from "./aftersaleApi";

const usd = (amount: string) => ({ amount, currency: "USD" });

const page = {
  items: [
    {
      aftersaleNo: "AS1",
      orderNo: "S1",
      type: "REFUND_ONLY_SHIPPED",
      status: "WAIT_SELLER_AUDIT",
      initiator: "BUYER",
      reasonCode: "DEFECTIVE",
      applyAmount: usd("30.00"),
      refundStatus: "FAILED",
      riskFlag: "DEST_MISMATCH",
      firstItemTitle: "Kettle",
      nodeDeadlineAt: "2026-11-02T10:00:00Z",
    },
  ],
  total: 1,
  page: 1,
  size: 20,
};

const detail = (over: Record<string, unknown> = {}) => ({
  summary: { ...page.items[0], policyIn: false, refundTotal: null },
  systemTrigger: null,
  responsibility: "SELLER",
  description: "loose part",
  items: [
    { itemId: "9", offerId: "1", title: "Kettle", itemType: "GOODS", quantity: "1", maxRefundable: usd("30.00"), applyAmount: usd("30.00") },
    { itemId: "10", offerId: "2", title: "Filter", itemType: "GIFT", quantity: "1", maxRefundable: usd("0.00"), applyAmount: usd("0.00") },
  ],
  gifts: [{ giftItemId: "10", title: "Filter", quantity: "1", deductValue: usd("12.00"), handling: "RETURN", result: "PENDING" }],
  refundFreight: usd("0.00"),
  sellerBorneFreight: usd("0.00"),
  returnLabelFee: usd("0.00"),
  giftDeduction: usd("0.00"),
  caseNo: "CS1",
  returnShipment: { method: "BUYER_SELF", carrierCode: "UPS", trackingNo: "1Z", signedAt: "2026-11-01T10:00:00Z" },
  timeline: [{ actorType: "BUYER", action: "APPLY", content: "loose part", proposedAmount: usd("20.00"), at: "2026-11-01T10:00:00Z" }],
  actions: ["APPROVE", "REJECT", "NEGOTIATE", "INSPECT", "RETRY_REFUND"],
  ...over,
});

const result = { aftersaleNo: "AS1", status: "REFUNDING", actions: [] };

describe("售后处理（异常队列）", () => {
  beforeEach(() => {
    calls.length = 0;
  });
  afterEach(() => {
    cleanup();
    vi.unstubAllGlobals();
  });

  it("菜单：售后处理与验收权限其一可见；工具函数", () => {
    expect(filterMenu(MENU, new Set(["aftersale:inspect"])).find((m) => m.key === "cs")?.children?.map((c) => c.path)).toEqual(["/aftersales"]);
    expect(filterMenu(MENU, new Set(["aftersale:handle"])).find((m) => m.key === "cs")?.children).toHaveLength(1);
    expect(parseItems("9:2, 10\n")).toEqual([
      { itemId: "9", quantity: "2" },
      { itemId: "10", quantity: "1" },
    ]);
    expect(fmt(null)).toBe("—");
    expect(fmt(usd("1.00"))).toBe("$1.00");
  });

  it("队列页签、搜索、详情；试算后同意（按行金额与追加运费）", async () => {
    serve(
      { method: "POST", path: "/api/admin/v1/aftersales/AS1/refund-preview", body: { aftersaleNo: "AS1", lines: [{ itemId: "9", maxByQuantity: usd("30.00"), lineBalance: usd("30.00"), violation: "EXCEEDS_LINE_BALANCE" }], freightBalance: usd("5.00"), refundTotal: usd("33.00"), valid: false } },
      { method: "POST", path: "/api/admin/v1/aftersales/AS1/approve", body: result },
      { path: "/api/admin/v1/aftersales/AS1", body: detail() },
      { path: "/api/admin/v1/aftersales", body: page },
    );
    renderPage(<AftersalePage />);
    expect(await screen.findByText("Kettle")).toBeTruthy();
    expect(screen.getAllByText("退款失败").length).toBeGreaterThan(1);
    expect(screen.getByText("DEST_MISMATCH")).toBeTruthy();
    fireEvent.click(screen.getByRole("tab", { name: "待验收" }));
    await waitFor(() => expect(calls.some((c) => c.path.includes("queue=WAIT_INSPECT"))).toBe(true));
    fireEvent.change(screen.getByLabelText("售后单号或订单号"), { target: { value: "AS1" } });
    fireEvent.keyDown(screen.getByLabelText("售后单号或订单号"), { key: "Enter", code: "Enter", keyCode: 13 });
    await waitFor(() => expect(calls.some((c) => c.path.includes("keyword=AS1"))).toBe(true));

    fireEvent.click(await screen.findByRole("button", { name: "AS1" }));
    const drawer = await lastDialog();
    expect(await within(drawer).findByText("loose part", { selector: "td *, td" })).toBeTruthy();
    expect(within(drawer).getByText("CS1")).toBeTruthy();
    fireEvent.click(within(drawer).getByRole("button", { name: /同\s*意/ }));
    fireEvent.change(within(drawer).getByLabelText("同意金额 Kettle"), { target: { value: "31" } });
    fireEvent.change(within(drawer).getByLabelText("追加退运费"), { target: { value: "3" } });
    fireEvent.click(within(drawer).getByRole("button", { name: /试\s*算/ }));
    expect(await within(drawer).findByText("试算超限")).toBeTruthy();
    expect(within(drawer).getByText(/EXCEEDS_LINE_BALANCE/)).toBeTruthy();
    fireEvent.click(within(drawer).getByRole("button", { name: "确认同意" }));
    await waitFor(() => expect(calls.some((c) => c.method === "POST" && c.path.endsWith("/approve"))).toBe(true));
    const sent = calls.find((c) => c.path.endsWith("/approve"))!.body as Record<string, unknown>;
    expect(sent).toMatchObject({ approvedItems: [{ itemId: "9", amount: usd("31.00") }], refundFreight: usd("3.00") });
  });

  it("拒绝、协商、重试退款与验收（调低金额、赠品未退回）", async () => {
    serve(
      { method: "POST", path: "/api/admin/v1/aftersales/AS1/reject", body: { ...result, status: "REJECTED" } },
      { method: "POST", path: "/api/admin/v1/aftersales/AS1/negotiate", body: result },
      { method: "POST", path: "/api/admin/v1/aftersales/AS1/retry-refund", status: 409, body: { code: "AFTERSALE_DISPUTE_HOLD", message: "This order is under a payment dispute." } },
      { method: "POST", path: "/api/admin/v1/aftersales/AS1/inspect", body: result },
      { path: "/api/admin/v1/aftersales/AS1", body: detail() },
      { path: "/api/admin/v1/aftersales", body: page },
    );
    renderPage(<AftersalePage />);
    fireEvent.click(await screen.findByRole("button", { name: "AS1" }));
    const drawer = await lastDialog();
    await within(drawer).findByText("CS1");

    fireEvent.click(within(drawer).getByRole("button", { name: /拒\s*绝/ }));
    fireEvent.change(within(drawer).getByLabelText("拒绝理由"), { target: { value: "outside policy" } });
    fireEvent.click(within(drawer).getByRole("button", { name: /提\s*交/ }));
    await waitFor(() => expect(calls.some((c) => c.path.endsWith("/reject"))).toBe(true));

    fireEvent.click(await within(drawer).findByRole("button", { name: "留言 / 协商" }));
    fireEvent.change(within(drawer).getByLabelText("留言内容"), { target: { value: "checking" } });
    fireEvent.change(within(drawer).getByLabelText("提议金额"), { target: { value: "20" } });
    fireEvent.click(within(drawer).getByLabelText("仅内部可见"));
    fireEvent.click(within(drawer).getByRole("button", { name: /发\s*送/ }));
    await waitFor(() => expect(calls.some((c) => c.path.endsWith("/negotiate"))).toBe(true));
    expect(calls.find((c) => c.path.endsWith("/negotiate"))!.body).toMatchObject({ message: "checking", internalNote: true, proposedAmount: usd("20.00") });

    fireEvent.click(within(drawer).getByRole("button", { name: "重试退款" }));
    expect(await screen.findByText("This order is under a payment dispute.")).toBeTruthy();

    fireEvent.click(within(drawer).getByRole("button", { name: /验\s*收/ }));
    await pick("验收结果", "有缺陷", drawer);
    fireEvent.change(within(drawer).getByLabelText("调低金额 Kettle"), { target: { value: "25" } });
    fireEvent.click(within(drawer).getByLabelText(/赠品已退回/));
    fireEvent.click(within(drawer).getByLabelText(/回补可售/));
    fireEvent.change(within(drawer).getByLabelText("验收说明"), { target: { value: "scratched" } });
    fireEvent.click(within(drawer).getByRole("button", { name: "提交验收" }));
    await waitFor(() => expect(calls.some((c) => c.path.endsWith("/inspect"))).toBe(true));
    expect(calls.find((c) => c.path.endsWith("/inspect"))!.body).toMatchObject({
      result: "DEFECTIVE",
      remark: "scratched",
      restockItemIds: [],
      giftReturned: { "10": false },
      inspectedAmounts: { "9": usd("25.00") },
    });
  });

  it("补发审核（须寄回）与买家退款风险解除", async () => {
    serve(
      { method: "POST", path: "/api/admin/v1/aftersales/AS1/approve", body: result },
      { method: "POST", path: "/api/admin/v1/aftersales/buyers/77/refund-abuse", body: { buyerId: "77", level: "LOW", abuseListed: false, inrCount90d: 0, refundRate: "0" } },
      { path: "/api/admin/v1/aftersales/buyers/77/refund-risk", body: { buyerId: "77", level: "HIGH", abuseListed: true, inrCount90d: 2, refundRate: "0.6" } },
      { path: "/api/admin/v1/aftersales/AS1", body: detail({ summary: { ...page.items[0], type: "RESHIP" }, actions: ["APPROVE"] }) },
      { path: "/api/admin/v1/aftersales", body: page },
    );
    renderPage(<AftersalePage />);
    fireEvent.click(await screen.findByRole("button", { name: "AS1" }));
    const drawer = await lastDialog();
    fireEvent.click(await within(drawer).findByRole("button", { name: /同\s*意/ }));
    fireEvent.click(within(drawer).getByLabelText("须寄回原件"));
    fireEvent.click(within(drawer).getByRole("button", { name: "确认同意" }));
    await waitFor(() => expect(calls.some((c) => c.path.endsWith("/approve"))).toBe(true));
    expect(calls.find((c) => c.path.endsWith("/approve"))!.body).toMatchObject({ reshipWithReturn: true });

    fireEvent.change(within(drawer).getByLabelText("买家 ID"), { target: { value: "77" } });
    fireEvent.keyDown(within(drawer).getByLabelText("买家 ID"), { key: "Enter", code: "Enter", keyCode: 13 });
    expect(await within(drawer).findByText("滥用名单")).toBeTruthy();
    fireEvent.click(within(drawer).getByRole("button", { name: "解除名单" }));
    await waitFor(() => expect(calls.some((c) => c.path.endsWith("/refund-abuse"))).toBe(true));
  });

  it("代客创建（强制退款）与缺货退款", async () => {
    serve(
      { method: "POST", path: "/api/admin/v1/aftersales/on-behalf", body: { aftersaleNo: "AS7", status: "REFUNDING" } },
      { method: "POST", path: "/api/admin/v1/aftersales/seller-refunds", status: 422, body: { code: "AFTERSALE_NOT_ELIGIBLE", message: "This item isn't eligible for this request." } },
      { path: "/api/admin/v1/aftersales", body: page },
    );
    renderPage(<AftersalePage />);
    fireEvent.click(await screen.findByRole("button", { name: "代客创建" }));
    let dialog = await lastDialog();
    fireEvent.change(within(dialog).getByLabelText("子单号"), { target: { value: "S1" } });
    fireEvent.change(within(dialog).getByLabelText("订单行"), { target: { value: "9:1" } });
    fireEvent.click(within(dialog).getByLabelText("强制退款"));
    fireEvent.click(within(dialog).getByRole("button", { name: /创\s*建/ }));
    await waitFor(() => expect(calls.some((c) => c.path.endsWith("/on-behalf"))).toBe(true));
    expect(calls.find((c) => c.path.endsWith("/on-behalf"))!.body).toMatchObject({
      orderNo: "S1",
      type: "REFUND_ONLY_SHIPPED",
      items: [{ itemId: "9", quantity: "1" }],
      reasonCode: "OTHER",
      force: true,
    });

    fireEvent.click(await screen.findByRole("button", { name: "缺货退款" }));
    dialog = await lastDialog();
    fireEvent.change(within(dialog).getByLabelText("子单号"), { target: { value: "S2" } });
    fireEvent.change(within(dialog).getByLabelText("订单行"), { target: { value: "11" } });
    fireEvent.click(within(dialog).getByRole("button", { name: /创\s*建/ }));
    expect(await screen.findByText("This item isn't eligible for this request.")).toBeTruthy();
  });
});
