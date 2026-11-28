import { cleanup, fireEvent, screen, waitFor, within } from "@testing-library/react";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { calls, lastDialog, pick, renderPage, serve } from "../../test-utils";
import { SourcingRulesPage, toSimLines } from "./SourcingRulesPage";
import { WarehousesPage } from "./WarehousesPage";
import { formatAreas, parseAreas } from "./warehouseApi";

const list = [
  {
    warehouseId: "1", code: "OAK1", name: "Oakland", type: "SELF_OPERATED", operatorType: "PLATFORM", state: "CA", city: "Oakland",
    postalCode: "94621", timezone: "America/Los_Angeles", cutoffTime: "14:00:00", handlingDays: 1, isDefault: true, status: "ACTIVE", priority: 100, capabilities: [], version: 0,
  },
  {
    warehouseId: "2", code: "TX1", name: "Dallas", type: "SELF_OPERATED", operatorType: "SELLER", state: "TX", city: "Dallas",
    postalCode: "75201", timezone: "America/Chicago", cutoffTime: "15:00:00", handlingDays: 2, isDefault: false, status: "SUSPENDED", priority: 50, capabilities: [], version: 3,
  },
];
const detail = {
  warehouseId: "2", code: "TX1", name: "Dallas", type: "SELF_OPERATED", operatorType: "SELLER", line1: "1 Main St", city: "Dallas", state: "TX",
  postalCode: "75201", country: "US", timezone: "America/Chicago", cutoffTime: "15:00:00", handlingDays: 2, capabilities: ["HAZMAT"],
  serviceAreas: [{ areaType: "STATE", areaCode: "AK", excluded: true }, { areaType: "ZIP3", areaCode: "750", excluded: false }],
  serviceCapabilities: [], priority: 50, isDefault: false, status: "SUSPENDED", version: 3,
};
const chain = {
  rules: [
    { ruleCode: "WHOLE_ORDER", sortOrder: 1, enabled: true, params: {} },
    { ruleCode: "NEAREST_ZONE", sortOrder: 2, enabled: true, params: {} },
    { ruleCode: "WAREHOUSE_PRIORITY", sortOrder: 3, enabled: true, params: {} },
  ],
  maxPackages: 3,
  allowSafetyStockFallback: false,
  version: 4,
};

describe("仓库管理", () => {
  beforeEach(() => {
    calls.length = 0;
  });
  afterEach(() => {
    cleanup();
    vi.unstubAllGlobals();
  });

  it("配送区域文本与接口互转", () => {
    expect(parseAreas("ca, !AK 941 94107")).toEqual([
      { areaType: "STATE", areaCode: "CA", excluded: false },
      { areaType: "STATE", areaCode: "AK", excluded: true },
      { areaType: "ZIP3", areaCode: "941", excluded: false },
      { areaType: "ZIP5", areaCode: "94107", excluded: false },
    ]);
    expect(formatAreas(detail.serviceAreas)).toBe("!AK, 750");
    expect(formatAreas(undefined)).toBe("");
  });

  it("列表展示默认仓与状态，新建仓库提交表单", async () => {
    serve(
      { method: "POST", path: "/api/admin/v1/inventory/warehouses", body: { warehouseId: "3" } },
      { path: "/api/admin/v1/inventory/warehouses", body: list },
    );
    renderPage(<WarehousesPage />);
    expect(await screen.findByText("OAK1")).toBeTruthy();
    expect(screen.getByText("默认仓")).toBeTruthy();
    // 操作列改为文字链接按钮后按钮文字也是“暂停”，只断言状态标签（变更 iteration-5 #797）
    expect(screen.getAllByText("暂停").some((el) => el.closest(".ant-tag"))).toBe(true);
    expect(screen.getByText("商家自管")).toBeTruthy();

    fireEvent.click(screen.getByRole("button", { name: "新建仓库" }));
    const dialog = await lastDialog();
    fireEvent.change(within(dialog).getByLabelText("编码"), { target: { value: "NJ1" } });
    fireEvent.change(within(dialog).getByLabelText("名称"), { target: { value: "Edison" } });
    fireEvent.change(within(dialog).getByLabelText("地址"), { target: { value: "1 Main St" } });
    fireEvent.change(within(dialog).getByLabelText("城市"), { target: { value: "Edison" } });
    fireEvent.change(within(dialog).getByLabelText("州"), { target: { value: "NJ" } });
    fireEvent.change(within(dialog).getByLabelText("邮编"), { target: { value: "08817" } });
    fireEvent.click(within(dialog).getByRole("checkbox", { name: "HAZMAT" }));
    fireEvent.click(within(dialog).getByRole("button", { name: /保\s*存/ }));
    await waitFor(() => expect(calls.some((c) => c.method === "POST")).toBe(true));
    const body = calls.find((c) => c.method === "POST")!.body as Record<string, unknown>;
    expect(body).toMatchObject({ code: "NJ1", state: "NJ", postalCode: "08817", cutoffTime: "14:00", operatorType: "PLATFORM", isDefault: false });
    expect(body.capabilities).toEqual(["HAZMAT"]);
  });

  it("新建供应商虚拟仓：缺省优先级改为 500、运营方为平台、不设默认", async () => {
    serve(
      { method: "POST", path: "/api/admin/v1/inventory/warehouses", body: { warehouseId: "4" } },
      { path: "/api/admin/v1/inventory/warehouses", body: list },
    );
    renderPage(<WarehousesPage />);
    expect(await screen.findByText("OAK1")).toBeTruthy();
    fireEvent.click(screen.getByRole("button", { name: "新建仓库" }));
    const dialog = await lastDialog();
    fireEvent.change(within(dialog).getByLabelText("编码"), { target: { value: "SUP1" } });
    fireEvent.change(within(dialog).getByLabelText("名称"), { target: { value: "Supplier Ontario" } });
    fireEvent.change(within(dialog).getByLabelText("地址"), { target: { value: "1 Supplier Way" } });
    fireEvent.change(within(dialog).getByLabelText("城市"), { target: { value: "Ontario" } });
    fireEvent.change(within(dialog).getByLabelText("州"), { target: { value: "CA" } });
    fireEvent.change(within(dialog).getByLabelText("邮编"), { target: { value: "91761" } });
    await pick("运营方", "商家配送", dialog);
    await pick("类型", "供应商虚拟仓", dialog);
    fireEvent.click(within(dialog).getByRole("button", { name: /保\s*存/ }));
    await waitFor(() => expect(calls.some((c) => c.method === "POST")).toBe(true));
    const body = calls.find((c) => c.method === "POST")!.body as Record<string, unknown>;
    expect(body).toMatchObject({ code: "SUP1", type: "SUPPLIER", operatorType: "PLATFORM", priority: 500, isDefault: false });
  });

  it("编辑带版本号；配送区域整体替换；启用仓库需确认", async () => {
    serve(
      { method: "PUT", path: "/api/admin/v1/inventory/warehouses/2/service-areas", status: 204 },
      { method: "PUT", path: "/api/admin/v1/inventory/warehouses/2", status: 204 },
      { method: "POST", path: "/api/admin/v1/inventory/warehouses/2/status", status: 204 },
      { path: "/api/admin/v1/inventory/warehouses/2", body: detail },
      { path: "/api/admin/v1/inventory/warehouses", body: list },
    );
    renderPage(<WarehousesPage />);
    await screen.findByText("TX1");
    fireEvent.click(screen.getAllByRole("button", { name: /编\s*辑/ })[1]);
    let dialog = await lastDialog();
    expect((within(dialog).getByLabelText("编码") as HTMLInputElement).disabled).toBe(true);
    await waitFor(() => expect((within(dialog).getByLabelText("截单时间") as HTMLInputElement).value).toBe("15:00"));
    fireEvent.click(within(dialog).getByRole("button", { name: /保\s*存/ }));
    await waitFor(() => expect(calls.some((c) => c.method === "PUT" && c.path.endsWith("/warehouses/2"))).toBe(true));
    expect(calls.find((c) => c.method === "PUT")!.body).toMatchObject({ version: 3, capabilities: ["HAZMAT"] });

    fireEvent.click(screen.getAllByRole("button", { name: /配送区域/ })[1]);
    dialog = await lastDialog();
    // 包含、排除分开用标签输入，不再手写“!AK, 750”（变更 iteration-5 #797）
    const include = await within(dialog).findByLabelText("配送范围");
    expect(within(dialog).getByTitle("750")).toBeTruthy();
    expect(within(dialog).getByTitle("AK")).toBeTruthy();
    fireEvent.click(within(dialog).getByTitle("750").parentElement!.querySelector(".ant-select-selection-item-remove")!);
    fireEvent.change(include, { target: { value: "TX" } });
    fireEvent.keyDown(include, { key: "Enter", code: "Enter", keyCode: 13 });
    fireEvent.click(within(dialog).getByRole("button", { name: /保\s*存/ }));
    await waitFor(() => expect(calls.some((c) => c.path.endsWith("/service-areas"))).toBe(true));
    expect(calls.find((c) => c.path.endsWith("/service-areas"))!.body).toEqual({
      areas: [
        { areaType: "STATE", areaCode: "TX", excluded: false },
        { areaType: "STATE", areaCode: "AK", excluded: true },
      ],
    });

    expect((screen.getAllByRole("button", { name: /暂\s*停/ })[0] as HTMLButtonElement).disabled).toBe(true);
    fireEvent.click(screen.getByRole("button", { name: /启\s*用/ }));
    fireEvent.click(await screen.findByRole("button", { name: /确\s*定|OK/ }));
    await waitFor(() => expect(calls.some((c) => c.path.endsWith("/status"))).toBe(true));
    expect(calls.find((c) => c.path.endsWith("/status"))!.body).toEqual({ status: "ACTIVE" });
  });

  it("保存失败提示后端错误", async () => {
    serve(
      { method: "POST", path: "/api/admin/v1/inventory/warehouses", status: 409, body: { code: "INV_WAREHOUSE_CODE_DUPLICATE", message: "A warehouse with this code already exists." } },
      { path: "/api/admin/v1/inventory/warehouses", body: list },
    );
    renderPage(<WarehousesPage />);
    await screen.findByText("OAK1");
    fireEvent.click(screen.getByRole("button", { name: "新建仓库" }));
    const dialog = await lastDialog();
    for (const [label, value] of [["编码", "OAK1"], ["名称", "X"], ["地址", "1 St"], ["城市", "Oakland"], ["州", "CA"], ["邮编", "94621"]]) {
      fireEvent.change(within(dialog).getByLabelText(label), { target: { value } });
    }
    fireEvent.click(within(dialog).getByRole("button", { name: /保\s*存/ }));
    expect(await screen.findByText("A warehouse with this code already exists.")).toBeTruthy();
  });
});

describe("选仓规则", () => {
  beforeEach(() => {
    calls.length = 0;
  });
  afterEach(() => {
    cleanup();
    vi.unstubAllGlobals();
  });

  it("模拟商品行：空行忽略、数量缺省 1（原手写“9001 x2”改为逐行表单，变更 iteration-5 #797）", () => {
    expect(toSimLines([{ offerId: " 9001 ", quantity: 2 }, { offerId: "9002" }, { offerId: "" }, { offerId: "9003", quantity: 3 }])).toEqual([
      { offerId: "9001", quantity: "2" },
      { offerId: "9002", quantity: "1" },
      { offerId: "9003", quantity: "3" },
    ]);
  });

  it("调整顺序、停用规则、改参数后确认发布", async () => {
    serve(
      { method: "PUT", path: "/api/admin/v1/inventory/sourcing/rule-chain", status: 204 },
      { path: "/api/admin/v1/inventory/sourcing/rule-chain", body: chain },
    );
    renderPage(<SourcingRulesPage />);
    expect(await screen.findByText("整单优先")).toBeTruthy();
    fireEvent.click(screen.getByRole("button", { name: "上移 仓库优先级" }));
    fireEvent.click(screen.getByRole("switch", { name: "启用 整单优先" }));
    fireEvent.change(screen.getByLabelText("分区容差"), { target: { value: "1" } });
    fireEvent.click(screen.getByRole("button", { name: /发\s*布/ }));
    fireEvent.click(await screen.findByRole("button", { name: /确\s*定|OK/ }));
    await waitFor(() => expect(calls.some((c) => c.method === "PUT")).toBe(true));
    const body = calls.find((c) => c.method === "PUT")!.body as typeof chain;
    expect(body.version).toBe(4);
    expect(body.rules.map((r) => `${r.sortOrder}:${r.ruleCode}:${r.enabled}`)).toEqual([
      "1:WHOLE_ORDER:false",
      "2:WAREHOUSE_PRIORITY:true",
      "3:NEAREST_ZONE:true",
    ]);
    expect(body.rules[2].params).toEqual({ zoneTolerance: 1 });
  });

  it("单笔模拟用未发布规则，历史模拟展示拆单率", async () => {
    serve(
      {
        method: "POST",
        path: "/api/admin/v1/inventory/sourcing/simulate",
        body: {
          trace: [{ ruleCode: "NEAREST_ZONE", keptWarehouseIds: ["2"], reason: "zone <= 2" }],
          allocations: [{ offerId: "9001", warehouseId: "2", deliverable: true }, { offerId: "9002", deliverable: false }],
          sampleSize: 1,
        },
      },
      { path: "/api/admin/v1/inventory/sourcing/rule-chain", body: chain },
    );
    renderPage(<SourcingRulesPage />);
    await screen.findByText("整单优先");
    fireEvent.click(screen.getByRole("tab", { name: "模拟" }));
    fireEvent.change(await screen.findByLabelText("收货邮编"), { target: { value: "10001" } });
    fireEvent.change(screen.getByLabelText("商品 ID 1"), { target: { value: "9001" } });
    fireEvent.change(screen.getByLabelText("数量 1"), { target: { value: "2" } });
    fireEvent.click(screen.getByRole("button", { name: "+ 添加商品" }));
    fireEvent.change(screen.getByLabelText("商品 ID 2"), { target: { value: "9002" } });
    fireEvent.click(screen.getByRole("button", { name: /单笔模拟/ }));
    expect(await screen.findByText(/保留仓 2/)).toBeTruthy();
    expect(screen.getByText("缺货")).toBeTruthy();
    const single = calls.find((c) => c.method === "POST")!.body as Record<string, unknown>;
    expect(single).toMatchObject({ shipToZip: "10001", lines: [{ offerId: "9001", quantity: "2" }, { offerId: "9002", quantity: "1" }] });
    expect((single.rules as unknown[]).length).toBe(3);

    serve(
      { method: "POST", path: "/api/admin/v1/inventory/sourcing/simulate", body: { trace: [], allocations: [], splitRate: "0.25", avgZone: "3.5", sampleSize: 8 } },
      { path: "/api/admin/v1/inventory/sourcing/rule-chain", body: chain },
    );
    fireEvent.click(screen.getByRole("button", { name: /历史批量模拟/ }));
    expect(await screen.findByText("0.25")).toBeTruthy();
    expect(screen.getByText("3.5")).toBeTruthy();
  });

  it("模拟失败提示；选仓日志按单号搜索并展开明细", async () => {
    serve(
      { method: "POST", path: "/api/admin/v1/inventory/sourcing/simulate", status: 400, body: { code: "COMMON_INVALID_ARGUMENT", message: "shipToZip and lines are required." } },
      {
        path: "/api/admin/v1/inventory/sourcing/logs",
        body: {
          items: [
            {
              bizNo: "P1", shipToZip: "10001", split: true, fallbackUsed: false, createdAt: "2026-11-23T10:00:00Z",
              ruleTrace: [{ ruleCode: "WHOLE_ORDER", keptWarehouseIds: ["1", "2"], reason: "can ship all remaining items" }],
              excluded: [{ code: "TX1", reason: "OUT_OF_SERVICE_AREA" }],
            },
          ],
          total: 1, page: 1, size: 20,
        },
      },
      { path: "/api/admin/v1/inventory/sourcing/rule-chain", body: chain },
    );
    renderPage(<SourcingRulesPage />);
    await screen.findByText("整单优先");
    fireEvent.click(screen.getByRole("tab", { name: "模拟" }));
    fireEvent.click(await screen.findByRole("button", { name: "单笔模拟" }));
    expect(await screen.findByText("shipToZip and lines are required.")).toBeTruthy();

    fireEvent.click(screen.getByRole("tab", { name: "选仓日志" }));
    expect(await screen.findByText("P1")).toBeTruthy();
    // 表头 + 标签；视口内滚动的表格多渲染一份表头，改为断言标签存在（变更 iteration-5 #797）
    expect(screen.getAllByText("拆仓").some((el) => el.closest(".ant-tag"))).toBe(true);
    fireEvent.change(screen.getByLabelText("按单号搜索"), { target: { value: "P1" } });
    fireEvent.keyDown(screen.getByLabelText("按单号搜索"), { key: "Enter", code: "Enter" });
    await waitFor(() => expect(calls.some((c) => c.path.includes("bizNo=P1"))).toBe(true));
        await screen.findByText("P1");
    await waitFor(() => expect(document.querySelector("tbody .ant-table-row-expand-icon-cell button")).toBeTruthy());
    fireEvent.click(document.querySelector("tbody .ant-table-row-expand-icon-cell button")!);
    expect(await screen.findByText(/排除 TX1：OUT_OF_SERVICE_AREA/)).toBeTruthy();
  });
});
