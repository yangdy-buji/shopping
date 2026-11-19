import { cleanup, fireEvent, screen, waitFor } from "@testing-library/react";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { calls, renderPage, serve } from "../../test-utils";
import { PurchaseOrderBoardPage } from "./PurchaseOrderBoardPage";
import { FINANCE, session, supplier } from "./supply.test-utils";

const summary = {
  poNo: "PO900",
  orderNo: "SO900",
  deliveryNo: "DL900",
  supplierName: "Acme Manual",
  status: "SUBMITTING",
  stage: "WAITING_OPERATOR",
  shipToMasked: "J*** · CA 917**",
  expectedTotal: { amount: "7.80", currency: "USD" },
};

describe("采购单看板", () => {
  beforeEach(() => {
    calls.length = 0;
  });
  afterEach(() => {
    cleanup();
    vi.unstubAllGlobals();
  });

  it("八栏计数与积压指标；点栏目筛选；详情显示状态流水、收件人掩码", async () => {
    serve(
      session(FINANCE),
      { path: "/api/admin/v1/supply/purchase-orders/board", body: { counts: { PENDING: 1, SUBMITTING: 4 }, pendingBacklog: 1, awaitingPaymentBacklog: 0, acceptedNotShipped24h: 2 } },
      {
        path: "/api/admin/v1/supply/purchase-orders/PO900",
        body: { summary, routeSeq: 1, attempt: 1, lines: [], shipments: [], calls: [{ operation: "SUBMIT", outcome: "IN_PROGRESS", at: "2026-11-19T01:00:00Z" }], exceptions: [] },
      },
      { path: "/api/admin/v1/supply/purchase-orders", body: [summary] },
      { path: "/api/admin/v1/supply/suppliers", body: [supplier] },
    );
    renderPage(<PurchaseOrderBoardPage />);
    expect(await screen.findByText(/付款后 24 小时未发货/)).toBeTruthy();
    expect(screen.getByText("待充值")).toBeTruthy();
    fireEvent.click(screen.getAllByText("提交中")[0]);
    await waitFor(() => expect(calls.some((c) => c.path.includes("/purchase-orders?status=SUBMITTING"))).toBe(true));
    fireEvent.click(await screen.findByText("PO900"));
    expect(await screen.findByText("SUBMIT")).toBeTruthy();
    expect(screen.getAllByText("J*** · CA 917**").length).toBeGreaterThan(0);
  });
});
