import { cleanup, fireEvent, screen, waitFor } from "@testing-library/react";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { calls, renderPage, serve } from "../../test-utils";
import { OrdersPage } from "./OrdersPage";
import { PurchaseLimitPanel } from "./PurchaseLimitPanel";

const page = {
  items: [
    { orderNo: "S1", parentOrderNo: "P1", status: "WAIT_SHIP", buyerMasked: "t***@example.test", itemCount: 2, payAmount: { amount: "166.21", currency: "USD" }, createdAt: "2026-11-01T10:00:00Z" },
  ],
  total: 1,
  page: 1,
  size: 20,
};
const detail = {
  orderNo: "S1",
  parentOrderNo: "P1",
  status: "WAIT_SHIP",
  statusText: "待发货",
  receiver: { name: "A***", phone: "***0100", address: "***", state: "TX", zip: "733**" },
  lines: [{ itemId: "9", itemType: "GOODS", title: "Air Purifier", saleAttrs: ["White"], unitPrice: { amount: "129.00", currency: "USD" }, quantity: "1", payAmount: { amount: "138.35", currency: "USD" } }],
  price: { itemAmount: { amount: "148.99", currency: "USD" }, freight: { amount: "5.99", currency: "USD" }, tax: { amount: "11.23", currency: "USD" }, payAmount: { amount: "166.21", currency: "USD" } },
  paymentMethodBrief: "Visa •••• 4242",
  payDeadline: "2026-11-01T10:15:00Z",
  closeReason: "PAY_TIMEOUT",
  actions: [],
};
const logs = [
  { event: "CREATE", to: "WAIT_PAY", operatorType: "BUYER", at: "2026-11-01T10:00:00Z" },
  { event: "PAY", from: "WAIT_PAY", to: "WAIT_SHIP", operatorType: "SYSTEM", at: "2026-11-01T10:01:00Z" },
];

describe("交易后台", () => {
  beforeEach(() => {
    calls.length = 0;
  });
  afterEach(() => {
    cleanup();
    vi.unstubAllGlobals();
  });

  it("订单查询：按条件查询，详情含脱敏收货人、金额与状态日志", async () => {
    serve(
      { path: "/api/admin/v1/orders/S1/logs", body: logs },
      { path: "/api/admin/v1/orders/S1", body: detail },
      { path: "/api/admin/v1/orders", body: page },
    );
    renderPage(<OrdersPage />);
    expect(await screen.findByText("t***@example.test")).toBeTruthy();
    expect(screen.getByText("$166.21")).toBeTruthy();
    fireEvent.change(screen.getByLabelText("父单号"), { target: { value: "P1" } });
    fireEvent.click(screen.getByRole("button", { name: /查\s*询/ }));
    await waitFor(() => expect(calls.some((c) => c.path.includes("parentOrderNo=P1"))).toBe(true));

    fireEvent.click(screen.getByRole("button", { name: "S1" }));
    expect(await screen.findByText("Visa •••• 4242")).toBeTruthy();
    expect(screen.getByText(/A\*\*\*/)).toBeTruthy();
    expect(screen.getByText("PAY_TIMEOUT")).toBeTruthy();
    expect(await screen.findByText(/PAY WAIT_PAY → WAIT_SHIP/)).toBeTruthy();
  });

  it("限购：读取当前规则，保存单笔与每人周期上限", async () => {
    serve(
      { method: "POST", path: "/api/admin/v1/purchase-limits", body: { id: "5" } },
      { path: "/api/admin/v1/purchase-limits", body: [{ id: "5", scope: "OFFER", scopeId: "7001", perOrderMax: "3", perBuyerMax: "2", window: "DAY", hot: true, status: "ACTIVE" }] },
    );
    renderPage(<PurchaseLimitPanel offerId="7001" />);
    expect(await screen.findByText("热门", { selector: ".ant-tag" })).toBeTruthy();
    expect(screen.getAllByText("每天").length).toBeGreaterThan(0);
    fireEvent.click(screen.getByRole("button", { name: /保存限购/ }));
    await waitFor(() => expect(calls.some((c) => c.method === "POST")).toBe(true));
    expect(calls.find((c) => c.method === "POST")!.body).toMatchObject({
      id: "5",
      scope: "OFFER",
      scopeId: "7001",
      perOrderMax: "3",
      perBuyerMax: "2",
      window: "DAY",
      hot: true,
    });
  });

  it("限购：保存失败提示原因；未设置时说明全站默认", async () => {
    serve(
      { method: "POST", path: "/api/admin/v1/purchase-limits", status: 400, body: { code: "TRADE_LIMIT_RULE_INVALID", message: "Set a per-order or per-customer limit." } },
      { path: "/api/admin/v1/purchase-limits", body: [] },
    );
    renderPage(<PurchaseLimitPanel offerId="7002" />);
    expect(await screen.findByText("未设置（按全站默认单笔 10 件）")).toBeTruthy();
    fireEvent.click(screen.getByRole("button", { name: /保存限购/ }));
    expect(await screen.findByText("Set a per-order or per-customer limit.")).toBeTruthy();
  });
});
