import { cleanup, fireEvent, screen, waitFor } from "@testing-library/react";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { calls, renderPage, serve } from "../../test-utils";
import { LedgerPage } from "./LedgerPage";

const usd = (amount: string) => ({ amount, currency: "USD" });

describe("账本查询", () => {
  beforeEach(() => {
    calls.length = 0;
  });
  afterEach(() => {
    cleanup();
    vi.unstubAllGlobals();
  });

  it("按业务单号查凭证与分录，按科目前缀查余额", async () => {
    serve(
      {
        path: "/api/admin/v1/settlement/ledger/journals",
        body: [
          {
            journalNo: "JN1",
            bizType: "PAY",
            bizNo: "PO1-1",
            occurredAt: "2026-11-23T10:00:00Z",
            postings: [
              { accountCode: "BUYER_RECEIPT_SUSPENSE", direction: "D", amount: usd("81.45") },
              { accountCode: "SALES_TAX_PAYABLE", direction: "C", amount: usd("6.47") },
              { accountCode: "DEFERRED_REVENUE", direction: "C", amount: usd("74.98") },
            ],
          },
        ],
      },
      {
        path: "/api/admin/v1/settlement/ledger/balances",
        body: [{ accountCode: "DEFERRED_REVENUE", debit: usd("0.00"), credit: usd("74.98"), balance: usd("-74.98") }],
      },
    );
    renderPage(<LedgerPage />);
    expect(await screen.findByText("输入业务单号查询凭证")).toBeTruthy();
    expect(await screen.findByText("-74.98 USD")).toBeTruthy();

    fireEvent.change(screen.getByLabelText("业务单号"), { target: { value: " PO1-1 " } });
    fireEvent.keyDown(screen.getByLabelText("业务单号"), { key: "Enter", code: "Enter", keyCode: 13 });
    expect(await screen.findByText("JN1")).toBeTruthy();
    expect(await screen.findByText("81.45 USD")).toBeTruthy();
    expect(screen.getByText("6.47 USD")).toBeTruthy();
    expect(calls.some((c) => c.path === "/api/admin/v1/settlement/ledger/journals?bizNo=PO1-1")).toBe(true);

    fireEvent.change(screen.getByLabelText("科目前缀"), { target: { value: "DEFERRED_REVENUE" } });
    fireEvent.keyDown(screen.getByLabelText("科目前缀"), { key: "Enter", code: "Enter", keyCode: 13 });
    await waitFor(() =>
      expect(calls.some((c) => c.path === "/api/admin/v1/settlement/ledger/balances?accountPrefix=DEFERRED_REVENUE")).toBe(true),
    );
  });

  it("按子单号查询时显示收入确认核对与凭证类型", async () => {
    serve(
      { path: "/api/admin/v1/session", body: { staffId: "1", permissions: ["settlement:read"] } },
      {
        path: "/api/admin/v1/settlement/ledger/revenue-recognition",
        body: {
          orderNo: "PO1-1",
          deferredBooked: usd("74.98"),
          recognized: usd("74.98"),
          refundedBeforeRecognition: usd("0.00"),
          refundedAfterRecognition: usd("12.96"),
          deferredBalance: usd("0.00"),
          point: "SHIPPED",
          recognizedAt: "2026-11-24T10:00:00Z",
        },
      },
      {
        path: "/api/admin/v1/settlement/ledger/journals",
        body: [
          {
            journalNo: "JN2",
            bizType: "REVENUE",
            bizNo: "PO1-1",
            occurredAt: "2026-11-24T10:00:00Z",
            postings: [
              { accountCode: "DEFERRED_REVENUE", direction: "D", amount: usd("74.98") },
              { accountCode: "SELF_REVENUE", direction: "C", amount: usd("74.98") },
            ],
          },
        ],
      },
      { path: "/api/admin/v1/settlement/ledger/balances", body: [] },
    );
    renderPage(<LedgerPage />);
    fireEvent.change(await screen.findByLabelText("业务单号"), { target: { value: "PO1-1" } });
    fireEvent.keyDown(screen.getByLabelText("业务单号"), { key: "Enter", code: "Enter", keyCode: 13 });
    expect(await screen.findByText("转收入")).toBeTruthy();
    expect(await screen.findByText("收入确认")).toBeTruthy();
    expect(screen.getByText("$12.96")).toBeTruthy();
    expect(screen.getByText(/^发货/)).toBeTruthy();
  });
});
