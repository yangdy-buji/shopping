import { cleanup, fireEvent, screen, waitFor, within } from "@testing-library/react";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { calls, lastDialog, renderPage, serve } from "../../test-utils";
import { ManualOrdersPage } from "./ManualOrdersPage";

const waiting = {
  poNo: "PO900",
  orderNo: "SO900",
  supplierName: "Acme Manual",
  status: "SUBMITTING",
  stage: "WAITING_OPERATOR",
  shipToMasked: "J*** · CA 917**",
  expectedTotal: { amount: "7.80", currency: "USD" },
  lines: [{ itemId: "1", extVariantId: "MS-1", orderQty: 2, sourceQty: 2 }],
  shipments: [],
};

describe("人工采购单", () => {
  beforeEach(() => {
    calls.length = 0;
  });
  afterEach(() => {
    cleanup();
    vi.unstubAllGlobals();
  });

  it("待接单：收件人掩码，接单带供应商订单号与实付，查看收件信息取明文", async () => {
    serve(
      { method: "POST", path: "/api/admin/v1/supply/manual/purchase-orders/PO900/accept", body: { ...waiting, status: "ACCEPTED" } },
      {
        path: "/api/admin/v1/supply/manual/purchase-orders/PO900/ship-to",
        body: { name: "Jane Roe", phone: "555-0100", line1: "1 Main St", city: "Ontario", state: "CA", postalCode: "91761", country: "US" },
      },
      { path: "/api/admin/v1/supply/manual/purchase-orders", body: [waiting] },
    );
    renderPage(<ManualOrdersPage />);
    expect(await screen.findByText("PO900")).toBeTruthy();
    expect(screen.getByText("J*** · CA 917**")).toBeTruthy();

    fireEvent.click(screen.getByRole("button", { name: "查看收件信息" }));
    expect(await screen.findByText("Jane Roe")).toBeTruthy();

    fireEvent.click(screen.getByRole("button", { name: /接\s*单/ }));
    const dialog = await lastDialog();
    fireEvent.change(within(dialog).getByLabelText("供应商订单号（可空）"), { target: { value: "SUP-1001" } });
    fireEvent.change(within(dialog).getByLabelText("实付金额 USD（可空，空时按预期成本）"), { target: { value: "8.15" } });
    fireEvent.click(within(dialog).getByRole("button", { name: /确\s*定|OK/ }));
    await waitFor(() => expect(calls.some((c) => c.method === "POST" && c.path.endsWith("/accept"))).toBe(true));
    expect(calls.find((c) => c.path.endsWith("/accept"))!.body).toEqual({
      extOrderId: "SUP-1001",
      actualTotal: { amount: "8.15", currency: "USD" },
    });
  });
});
