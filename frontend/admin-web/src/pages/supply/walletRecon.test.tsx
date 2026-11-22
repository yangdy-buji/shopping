import { cleanup, fireEvent, screen, waitFor, within } from "@testing-library/react";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { calls, lastDialog, renderPage, serve } from "../../test-utils";
import { WalletReconPage } from "./WalletReconPage";
import { session } from "./supply.test-utils";

const wallet = {
  supplierId: "12",
  supplierName: "CJ",
  connectionId: "cj-main",
  available: { amount: "250.00", currency: "USD" },
  avgDailySpend: { amount: "100.00", currency: "USD" },
  lowWatermark: { amount: "300.00", currency: "USD" },
  daysLeft: 2.5,
  low: true,
  openDiffs: 1,
};
const diff = {
  id: "71",
  supplierId: "12",
  connectionId: "cj-main",
  businessDay: "2026-11-20",
  diffType: "AMOUNT_MISMATCH",
  refType: "PO",
  refId: "PO900",
  expected: { amount: "30.00", currency: "USD" },
  actual: { amount: "29.00", currency: "USD" },
  status: "OPEN",
  version: 1,
};

describe("资金对账", () => {
  beforeEach(() => {
    calls.length = 0;
  });
  afterEach(() => {
    cleanup();
    vi.unstubAllGlobals();
  });

  it("余额低于水位标红；对账差异标记已解决须写说明（平台 SPI S9）", async () => {
    serve(
      session(["supply:read", "supply:finance"]),
      { method: "POST", path: "/api/admin/v1/supply/finance/recon-diffs/71/resolve", body: { ...diff, status: "RESOLVED" } },
      { path: "/api/admin/v1/supply/finance/wallets", body: [wallet] },
      { path: "/api/admin/v1/supply/finance/recon-diffs", body: [diff] },
    );
    renderPage(<WalletReconPage />);
    expect(await screen.findByText("2.5")).toBeTruthy();
    expect(await screen.findByText("扣款金额不符（AMOUNT_MISMATCH）")).toBeTruthy();
    fireEvent.click(screen.getByRole("button", { name: /处\s*理/ }));
    const dialog = await lastDialog();
    fireEvent.change(within(dialog).getByLabelText("说明"), { target: { value: "CJ coupon applied" } });
    fireEvent.click(within(dialog).getByRole("button", { name: /确\s*定/ }));
    await waitFor(() => expect(calls.some((c) => c.method === "POST" && c.path.endsWith("/71/resolve"))).toBe(true));
    expect(calls.find((c) => c.path.endsWith("/resolve"))!.body).toEqual({ version: 1, outcome: "RESOLVED", note: "CJ coupon applied" });
  });
});
