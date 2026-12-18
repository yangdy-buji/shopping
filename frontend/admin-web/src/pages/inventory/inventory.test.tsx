import { cleanup, fireEvent, screen, waitFor, within } from "@testing-library/react";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { calls, renderPage, serve } from "../../test-utils";
import { AdjustmentTab } from "./AdjustmentTab";
import { ADJUSTMENT_TYPES, typeLabel } from "./adjustmentTypes";
import { InventoryPage } from "./InventoryPage";
import { LogTab } from "./LogTab";
import { StockTab } from "./StockTab";

const warehouses = [{ warehouseId: "1", code: "OAK1", name: "Oakland Fulfillment Center", isDefault: true, status: "ACTIVE" }];
const stocks = {
  items: [
    { offerId: "9001", productId: "8001", warehouseId: "1", warehouseCode: "OAK1", available: "7", locked: "3", committed: "0", defective: "1", safetyStock: "2", lowStockThreshold: "10", lowStock: true, inStock: true },
    { offerId: "9002", productId: "8002", title: "Blue Mug", warehouseId: "1", warehouseCode: "OAK1", available: "0", locked: "0", committed: "0", defective: "0", safetyStock: "0", lowStockThreshold: "10", lowStock: true, inStock: false },
  ],
  total: 2,
  page: 1,
  size: 20,
};
const adjustments = {
  items: [
    { adjustmentNo: "ADJ1", warehouseId: "1", type: "INBOUND", status: "DRAFT", items: [{ offerId: "9001", quantity: "10", unitCost: "5.00" }], createdAt: "2026-11-10T00:00:00Z" },
    { adjustmentNo: "ADJ2", warehouseId: "1", type: "STOCKTAKE", status: "CONFIRMED", items: [{ offerId: "9001", quantity: "8", beforeAvailable: "7", afterAvailable: "8" }] },
  ],
  total: 2,
  page: 1,
  size: 20,
};

describe("库存调整", () => {
  beforeEach(() => {
    calls.length = 0;
  });
  afterEach(() => {
    cleanup();
    vi.unstubAllGlobals();
  });

  it("页面含库存、调整单、流水三个页签", async () => {
    serve({ path: "/api/admin/v1/inventory/warehouses", body: warehouses }, { path: "/api/admin/v1/inventory/stocks", body: stocks });
    renderPage(<InventoryPage />);
    expect(await screen.findByText("Blue Mug")).toBeTruthy();
    expect(screen.getByRole("tab", { name: "调整单" })).toBeTruthy();
    expect(screen.getByRole("tab", { name: "流水" })).toBeTruthy();
  });

  it("库存列表：低库存筛选、搜索、设置安全库存", async () => {
    serve(
      { method: "PUT", path: "/api/admin/v1/inventory/stocks/9001/safety-stock", status: 204 },
      { path: "/api/admin/v1/inventory/warehouses", body: warehouses },
      { path: "/api/admin/v1/inventory/stocks", body: stocks },
    );
    renderPage(<StockTab />);
    expect(await screen.findByText("产品 8001")).toBeTruthy();
    expect(screen.getByText("无货")).toBeTruthy();
    expect(screen.getAllByText(/低库存/).length).toBeGreaterThan(1);

    fireEvent.click(screen.getByRole("checkbox", { name: "只看低库存" }));
    await waitFor(() => expect(calls.some((c) => c.path.includes("lowStockOnly=true"))).toBe(true));
    fireEvent.change(screen.getByLabelText("按 offerId / productId 搜索"), { target: { value: "9001" } });
    fireEvent.keyDown(screen.getByLabelText("按 offerId / productId 搜索"), { key: "Enter", code: "Enter" });
    await waitFor(() => expect(calls.some((c) => c.path.includes("keyword=9001"))).toBe(true));

    fireEvent.click(screen.getAllByRole("button", { name: "安全库存" })[0]);
    const dialog = await screen.findByRole("dialog");
    fireEvent.change(within(dialog).getByLabelText("安全库存"), { target: { value: "5" } });
    fireEvent.change(within(dialog).getByLabelText("低库存阈值"), { target: { value: "20" } });
    fireEvent.click(within(dialog).getByRole("button", { name: /保\s*存/ }));
    await waitFor(() => expect(calls.some((c) => c.method === "PUT")).toBe(true));
    expect(calls.find((c) => c.method === "PUT")!.body).toEqual({ warehouseId: "1", safetyStock: "5", lowStockThreshold: "20" });
  });

  it("从工作台库存预警进入（?lowStock=1）直接只看低库存", async () => {
    serve({ path: "/api/admin/v1/inventory/warehouses", body: warehouses }, { path: "/api/admin/v1/inventory/stocks", body: stocks });
    renderPage(<StockTab />, "/inventory?lowStock=1");
    await waitFor(() => expect(calls.some((c) => c.path.includes("lowStockOnly=true"))).toBe(true));
    expect((screen.getByRole("checkbox", { name: "只看低库存" }) as HTMLInputElement).checked).toBe(true);
  });

  it("安全库存保存失败时提示错误", async () => {
    serve(
      { method: "PUT", path: "/api/admin/v1/inventory/stocks/9001/safety-stock", status: 404, body: { code: "INV_STOCK_NOT_FOUND", message: "This item has no stock record in the warehouse." } },
      { path: "/api/admin/v1/inventory/warehouses", body: warehouses },
      { path: "/api/admin/v1/inventory/stocks", body: stocks },
    );
    renderPage(<StockTab />);
    fireEvent.click((await screen.findAllByRole("button", { name: "安全库存" }))[0]);
    const dialog = await screen.findByRole("dialog");
    fireEvent.click(within(dialog).getByRole("button", { name: /保\s*存/ }));
    expect(await screen.findByText("This item has no stock record in the warehouse.")).toBeTruthy();
  });

  it("调整单：列表、确认、取消、新建采购入库带幂等键", async () => {
    serve(
      { method: "POST", path: "/api/admin/v1/inventory/adjustments/ADJ1/confirm", status: 204 },
      { method: "POST", path: "/api/admin/v1/inventory/adjustments/ADJ1/cancel", status: 204 },
      { method: "POST", path: "/api/admin/v1/inventory/adjustments", status: 201, body: { adjustmentNo: "ADJ3" } },
      { path: "/api/admin/v1/inventory/adjustments", body: adjustments },
      { path: "/api/admin/v1/inventory/warehouses", body: warehouses },
    );
    renderPage(<AdjustmentTab />);
    expect(await screen.findByText("ADJ1")).toBeTruthy();
    expect(screen.getByText("待确认")).toBeTruthy();
    expect(screen.getByText(/可售 7 → 8/)).toBeTruthy();

    fireEvent.click(screen.getByRole("button", { name: /确\s*认/ }));
    fireEvent.click(await screen.findByRole("button", { name: /确\s*定|OK/ }));
    await waitFor(() => expect(calls.some((c) => c.path.endsWith("/ADJ1/confirm"))).toBe(true));
    fireEvent.click(screen.getByRole("button", { name: /取\s*消/ }));
    const okButtons = await screen.findAllByRole("button", { name: /确\s*定|OK/ });
    fireEvent.click(okButtons[okButtons.length - 1]);
    await waitFor(() => expect(calls.some((c) => c.path.endsWith("/ADJ1/cancel"))).toBe(true));

    fireEvent.click(screen.getByRole("button", { name: "新建调整单" }));
    const dialog = (await screen.findByLabelText("offerId 1")).closest("[role=dialog]") as HTMLElement;
    fireEvent.change(within(dialog).getByLabelText("offerId 1"), { target: { value: "9001" } });
    fireEvent.change(within(dialog).getByLabelText("数量 1"), { target: { value: "10" } });
    fireEvent.change(within(dialog).getByLabelText("采购单价 1"), { target: { value: "5.00" } });
    fireEvent.change(within(dialog).getByLabelText("供应商"), { target: { value: "Acme" } });
    fireEvent.click(within(dialog).getByRole("button", { name: "添加一行" }));
    fireEvent.click(within(dialog).getAllByRole("button", { name: /删\s*除/ })[1]);
    fireEvent.click(within(dialog).getByRole("button", { name: /提\s*交/ }));
    await waitFor(() => expect(calls.some((c) => c.method === "POST" && c.path === "/api/admin/v1/inventory/adjustments")).toBe(true));
    const post = calls.find((c) => c.method === "POST" && c.path === "/api/admin/v1/inventory/adjustments")!;
    expect(post.body).toMatchObject({ warehouseId: "1", type: "INBOUND", supplierName: "Acme", lines: [{ offerId: "9001", quantity: "10", unitCost: "5.00" }] });
    const init = (vi.mocked(fetch).mock.calls.find((c) => String(c[0]) === "/api/admin/v1/inventory/adjustments" && c[1]?.method === "POST")![1]!);
    expect(new Headers(init.headers).get("Idempotency-Key")).toBeTruthy();
  });

  it("调整单：处置类显示回收金额，提交失败提示错误；按状态筛选", async () => {
    serve(
      { method: "POST", path: "/api/admin/v1/inventory/adjustments", status: 422, body: { code: "INV_QUANTITY_INVALID", message: "Quantity is invalid." } },
      { path: "/api/admin/v1/inventory/adjustments", body: adjustments },
      { path: "/api/admin/v1/inventory/warehouses", body: warehouses },
    );
    renderPage(<AdjustmentTab />);
    await screen.findByText("ADJ1");
    fireEvent.mouseDown(screen.getByLabelText("状态"));
    fireEvent.click(await screen.findByTitle("已确认"));
    await waitFor(() => expect(calls.some((c) => c.path.includes("status=CONFIRMED"))).toBe(true));

    fireEvent.click(screen.getByRole("button", { name: "新建调整单" }));
    const dialog = (await screen.findByLabelText("offerId 1")).closest("[role=dialog]") as HTMLElement;
    fireEvent.mouseDown(within(dialog).getByLabelText("调整类型"));
    fireEvent.click(await screen.findByTitle("残次清货"));
    expect(await within(dialog).findByLabelText("回收金额")).toBeTruthy();
    expect(within(dialog).queryByLabelText("采购单价 1")).toBeNull();
    fireEvent.change(within(dialog).getByLabelText("offerId 1"), { target: { value: "9001" } });
    fireEvent.change(within(dialog).getByLabelText("数量 1"), { target: { value: "1" } });
    fireEvent.click(within(dialog).getByRole("button", { name: /提\s*交/ }));
    expect(await screen.findByText("Quantity is invalid.")).toBeTruthy();
  });

  it("流水：按 offerId 与业务单号查询", async () => {
    serve({
      path: "/api/admin/v1/inventory/logs",
      body: {
        items: [
          { id: "1", offerId: "9001", bizType: "LOCK", bizNo: "P1", deltaAvailable: "-3", deltaLocked: "3", deltaCommitted: "0", deltaDefective: "0", afterAvailable: "7", afterLocked: "3", afterCommitted: "0", afterDefective: "0", operator: "SYSTEM", createdAt: "2026-11-10T00:00:00Z" },
        ],
        total: 1,
        page: 1,
        size: 50,
      },
    });
    renderPage(<LogTab />);
    expect(await screen.findByText("下单预占")).toBeTruthy(); // 流水类型改为中文名（变更 iteration-5 #797）
    expect(screen.getByText("-3 → 7")).toBeTruthy();
    expect(screen.getByText("+3 → 3")).toBeTruthy();
    fireEvent.change(screen.getByLabelText("按 offerId 查询"), { target: { value: "9001" } });
    fireEvent.keyDown(screen.getByLabelText("按 offerId 查询"), { key: "Enter", code: "Enter" });
    fireEvent.change(screen.getByLabelText("按业务单号查询"), { target: { value: "P1" } });
    fireEvent.keyDown(screen.getByLabelText("按业务单号查询"), { key: "Enter", code: "Enter" });
    await waitFor(() => expect(calls.some((c) => c.path.includes("offerId=9001") && c.path.includes("bizNo=P1"))).toBe(true));
  });
});

describe("调整单类型", () => {
  it("期初库存只显示名称，不在新建下拉框里（变更 iteration-4 #405）", () => {
    expect(typeLabel("OPENING")).toBe("期初库存");
    expect(typeLabel("INBOUND")).toBe("采购入库");
    expect(typeLabel("UNKNOWN")).toBe("UNKNOWN");
    expect(ADJUSTMENT_TYPES.map((t) => t.value)).not.toContain("OPENING");
  });
});
