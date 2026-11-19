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

  it("待发货：从字典选承运商录入运单号；已发货：登记签收与追加包裹", async () => {
    const accepted = { ...waiting, status: "ACCEPTED", stage: null, actualTotal: { amount: "8.15", currency: "USD" } };
    const shipped = { ...accepted, status: "SHIPPED", shipments: [{ trackingNo: "TRK1", carrierCode: "USPS", status: "ACTIVE" }] };
    serve(
      { method: "POST", path: "/api/admin/v1/supply/manual/purchase-orders/PO900/ship", body: shipped },
      { method: "POST", path: "/api/admin/v1/supply/manual/purchase-orders/PO900/delivered", body: { ...shipped, status: "DELIVERED" } },
      { path: "/api/admin/v1/supply/manual/carriers", body: [{ carrierCode: "USPS", name: "USPS" }] },
      { path: "/api/admin/v1/supply/manual/purchase-orders?tab=AWAITING_SHIPMENT", body: [accepted] },
      { path: "/api/admin/v1/supply/manual/purchase-orders?tab=SHIPPED", body: [shipped] },
      { path: "/api/admin/v1/supply/manual/purchase-orders", body: [] },
    );
    renderPage(<ManualOrdersPage />);
    fireEvent.click(await screen.findByRole("tab", { name: "待发货" }));
    fireEvent.click(await screen.findByRole("button", { name: "录入运单号" }));
    const dialog = await lastDialog();
    fireEvent.mouseDown(within(dialog).getByRole("combobox"));
    fireEvent.click(await screen.findByTitle("USPS"));
    fireEvent.change(within(dialog).getByLabelText("运单号"), { target: { value: "TRK1" } });
    fireEvent.click(within(dialog).getByRole("button", { name: /确\s*定|OK/ }));
    await waitFor(() => expect(calls.some((c) => c.method === "POST" && c.path.endsWith("/ship"))).toBe(true));
    expect(calls.find((c) => c.path.endsWith("/ship"))!.body).toEqual({ carrierCode: "USPS", trackingNo: "TRK1" });

    fireEvent.click(screen.getByRole("tab", { name: "已发货" }));
    expect((await screen.findAllByText("TRK1")).length).toBeGreaterThan(0);
    expect(screen.getByRole("button", { name: "追加包裹" })).toBeTruthy();
    fireEvent.click(screen.getByRole("button", { name: "登记签收" }));
    await waitFor(() => expect(calls.some((c) => c.method === "POST" && c.path.endsWith("/delivered"))).toBe(true));
  });

  it("拒单选原因；失败时提示错误", async () => {
    serve(
      { method: "POST", path: "/api/admin/v1/supply/manual/purchase-orders/PO900/reject", status: 409, body: { code: "SUP_MANUAL_STATUS", message: "采购单当前状态不允许该操作。" } },
      { path: "/api/admin/v1/supply/manual/purchase-orders/PO900/ship-to", status: 404 },
      { path: "/api/admin/v1/supply/manual/purchase-orders", body: [waiting] },
    );
    renderPage(<ManualOrdersPage />);
    fireEvent.click(await screen.findByRole("button", { name: "查看收件信息" }));
    fireEvent.click(await screen.findByRole("button", { name: /拒\s*单/ }));
    const dialog = await lastDialog();
    fireEvent.mouseDown(within(dialog).getByRole("combobox"));
    fireEvent.click(await screen.findByTitle("OUT_OF_STOCK"));
    fireEvent.click(within(dialog).getByRole("button", { name: /确\s*定|OK/ }));
    await waitFor(() => expect(calls.some((c) => c.method === "POST" && c.path.endsWith("/reject"))).toBe(true));
    expect(calls.find((c) => c.path.endsWith("/reject"))!.body).toEqual({ reasonCode: "OUT_OF_STOCK" });
    expect(await screen.findByText("采购单当前状态不允许该操作。")).toBeTruthy();
  });

  it("库存录入（S8）：选人工供应商与货源变体，录入现货件数", async () => {
    serve(
      { method: "POST", path: "/api/admin/v1/supply/manual/stock", body: { supplierId: "11", extVariantId: "MS-1", available: 20, syncedBindings: 1 } },
      { path: "/api/admin/v1/supply/source-products", body: [{ sourceProductId: "31", title: "Mug", variants: [{ sourceVariantId: "41", extVariantId: "MS-1" }] }] },
      { path: "/api/admin/v1/supply/suppliers", body: [{ supplierId: "11", name: "Acme Manual", providerCode: "manual" }] },
      { path: "/api/admin/v1/supply/manual/purchase-orders", body: [] },
    );
    renderPage(<ManualOrdersPage />);
    fireEvent.click(await screen.findByRole("button", { name: "库存录入" }));
    const dialog = await lastDialog();
    const boxes = within(dialog).getAllByRole("combobox");
    fireEvent.mouseDown(boxes[0]);
    fireEvent.click(await screen.findByTitle("Acme Manual"));
    fireEvent.mouseDown(within(dialog).getAllByRole("combobox")[1]);
    fireEvent.click(await screen.findByTitle("Mug · MS-1"));
    fireEvent.change(within(dialog).getByLabelText("现货件数"), { target: { value: "20" } });
    fireEvent.click(within(dialog).getByRole("button", { name: /确\s*定|OK/ }));
    await waitFor(() => expect(calls.some((c) => c.method === "POST" && c.path.endsWith("/manual/stock"))).toBe(true));
    expect(calls.find((c) => c.path.endsWith("/manual/stock"))!.body).toEqual({ supplierId: "11", extVariantId: "MS-1", available: 20 });
  });

  it("按行部分发货（S8）：勾选后只带填了件数的行", async () => {
    const accepted = { ...waiting, status: "ACCEPTED", stage: null, lines: [...waiting.lines, { itemId: "2", extVariantId: "MS-2", orderQty: 1, sourceQty: 1 }] };
    serve(
      { method: "POST", path: "/api/admin/v1/supply/manual/purchase-orders/PO900/ship", body: { ...accepted, status: "SHIPPED" } },
      { path: "/api/admin/v1/supply/manual/carriers", body: [{ carrierCode: "USPS", name: "USPS" }] },
      { path: "/api/admin/v1/supply/manual/purchase-orders?tab=AWAITING_SHIPMENT", body: [accepted] },
      { path: "/api/admin/v1/supply/manual/purchase-orders", body: [] },
    );
    renderPage(<ManualOrdersPage />);
    fireEvent.click(await screen.findByRole("tab", { name: "待发货" }));
    fireEvent.click(await screen.findByRole("button", { name: "录入运单号" }));
    const dialog = await lastDialog();
    fireEvent.mouseDown(within(dialog).getByRole("combobox"));
    fireEvent.click(await screen.findByTitle("USPS"));
    fireEvent.change(within(dialog).getByLabelText("运单号"), { target: { value: "TRK2" } });
    fireEvent.click(within(dialog).getByText("按行部分发货"));
    fireEvent.change(await within(dialog).findByLabelText("MS-1 × 2"), { target: { value: "1" } });
    fireEvent.click(within(dialog).getByRole("button", { name: /确\s*定|OK/ }));
    await waitFor(() => expect(calls.some((c) => c.method === "POST" && c.path.endsWith("/ship"))).toBe(true));
    expect(calls.find((c) => c.path.endsWith("/ship"))!.body).toEqual({ carrierCode: "USPS", trackingNo: "TRK2", lines: [{ itemId: "1", quantity: 1 }] });
  });
});
