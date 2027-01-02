import { cleanup, fireEvent, screen, waitFor, within } from "@testing-library/react";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { filterMenu, MENU } from "../../menu";
import { calls, lastDialog, renderPage, serve } from "../../test-utils";
import { ShippingCenterPage } from "./ShippingCenterPage";
import { csvRowCount } from "./shippingApi";

const base = "/api/admin/v1/fulfillment";
const row = (over: Record<string, unknown> = {}) => ({
  deliveryNo: "DL1",
  orderNo: "O1",
  deliveryBy: "PLATFORM",
  deliveryType: "NORMAL",
  itemsSummary: "Widget x2",
  shipToCityState: "Austin, TX",
  status: "PENDING_LABEL",
  signatureRequired: false,
  insured: false,
  addressChanged: false,
  addressVersion: 1,
  currentShipBy: "2026-12-10T08:00:00Z",
  ...over,
});
const page = (items: unknown[]) => ({ items, total: items.length, page: 1, size: 20 });

describe("发货中心", () => {
  beforeEach(() => {
    calls.length = 0;
  });
  afterEach(() => {
    cleanup();
    vi.unstubAllGlobals();
  });

  it("菜单按 fulfillment:ship 显示；CSV 行数不含表头", () => {
    const menu = filterMenu(MENU, new Set(["fulfillment:ship"]));
    expect(menu.flatMap((g) => g.children ?? []).flatMap((m) => m.children ?? []).map((c) => c.path)).toContain("/fulfillment/shipping");
    expect(csvRowCount("deliveryNo,carrierCode\nDL1,USPS\n\nDL2,UPS\n")).toBe(2);
  });

  it("打单异常显示原因，批量打单逐单返回结果", async () => {
    serve(
      { method: "POST", path: `${base}/labels/batch`, body: [
        { deliveryNo: "DL1", success: true, packageNo: "PK1", trackingNo: "9400" },
        { deliveryNo: "DL2", success: false, failReason: "INSUFFICIENT_BALANCE" },
      ] },
      { path: `${base}/deliveries?tab=LABEL_FAILED`, body: page([row({ labelFailReason: "ADDRESS_INVALID", labelFailDetail: "105 收件地址不完整", signatureRequired: true, insured: true }), row({ deliveryNo: "DL2", labelFailReason: "INSUFFICIENT_BALANCE" })]) },
      { path: `${base}/deliveries`, body: page([row()]) },
      { path: `${base}/handovers`, body: [{ batchNo: "HB1", carrierCode: "USPS", date: "2026-12-10", packageCount: 3 }] },
    );
    renderPage(<ShippingCenterPage />);
    expect(await screen.findByText("Widget x2")).toBeTruthy();
    // 今日交接单收进页头按钮打开的抽屉（发货单表一屏可用）
    fireEvent.click(await screen.findByRole("button", { name: /今日交接单（1）/ }));
    expect(await screen.findByText("HB1")).toBeTruthy();
    expect(screen.getByText("本地批次")).toBeTruthy();
    fireEvent.click(screen.getByRole("tab", { name: "打单异常" }));
    expect(await screen.findByText("地址无效")).toBeTruthy();
    expect(screen.getByText("105 收件地址不完整")).toBeTruthy();
    expect(screen.getByText("签名件")).toBeTruthy();
    expect(screen.getByText("保价")).toBeTruthy();
    const checks = screen.getAllByRole("checkbox");
    fireEvent.click(checks[0]); // 全选
    fireEvent.click(screen.getByRole("button", { name: "批量打单" }));
    await waitFor(() => expect(calls.some((c) => c.path.endsWith("/labels/batch"))).toBe(true));
    expect(calls.find((c) => c.path.endsWith("/labels/batch"))!.body).toEqual({ deliveryNos: ["DL1", "DL2"], overrides: [] });
    expect(await screen.findByText(/DL1：已打单 9400；DL2：面单余额不足/)).toBeTruthy();
  });

  it("打印与作废：取所选发货单的待出库面单", async () => {
    const open = vi.fn();
    vi.stubGlobal("open", open);
    serve(
      { method: "POST", path: `${base}/labels/merge`, body: { batchNo: "LB1", downloadUrl: "/api/admin/v1/fulfillment/label-batches/LB1" } },
      { method: "POST", path: `${base}/packages/PK1/void`, status: 204 },
      { path: `${base}/orders/O1/packages`, body: [
        { packageNo: "PK1", direction: "OUTBOUND", bizNo: "DL1", status: "LABELED", items: [] },
        { packageNo: "PK0", direction: "OUTBOUND", bizNo: "DL1", status: "VOIDED", items: [] },
      ] },
      { path: `${base}/deliveries`, body: page([row({ status: "LABELED", trackingNo: "9400", serviceLevel: "USPS_GROUND_ADVANTAGE" })]) },
      { path: `${base}/handovers`, body: [] },
    );
    renderPage(<ShippingCenterPage />);
    await screen.findByText("9400");
    expect(screen.getByText("USPS Ground Advantage")).toBeTruthy();
    fireEvent.click(screen.getAllByRole("checkbox")[1]);
    fireEvent.click(screen.getByRole("button", { name: "打印面单" }));
    await waitFor(() => expect(open).toHaveBeenCalledWith("/api/admin/v1/fulfillment/label-batches/LB1", "_blank", "noopener"));
    expect(calls.find((c) => c.path.endsWith("/labels/merge"))!.body).toEqual({ packageNos: ["PK1"], content: "LABEL" });
    fireEvent.click(screen.getByRole("button", { name: "打印拣货单" }));
    await waitFor(() => expect(open).toHaveBeenCalledTimes(2));
    expect(calls.filter((c) => c.path.endsWith("/labels/merge"))[1].body).toEqual({ packageNos: ["PK1"], content: "PICK_LIST" });
    fireEvent.click(screen.getByRole("button", { name: /作废面单/ }));
    await waitFor(() => expect(calls.some((c) => c.path.endsWith("/PK1/void"))).toBe(true));
  });

  describe("打印面单时还没有面单（cn-#163）", () => {
    const pending = (outcome: Record<string, unknown>, packages: () => unknown[]) => {
      const win = { opener: {} as unknown, location: { href: "" }, close: vi.fn() };
      vi.stubGlobal("open", vi.fn(() => win));
      serve(
        { method: "POST", path: `${base}/labels/batch`, body: [{ deliveryNo: "DL1", ...outcome }] },
        { method: "POST", path: `${base}/labels/merge`, body: { batchNo: "LB1", downloadUrl: "/api/admin/v1/fulfillment/label-batches/LB1" } },
        { path: `${base}/orders/O1/packages`, body: { toJSON: packages } },
        { path: `${base}/deliveries`, body: page([row()]) },
        { path: `${base}/handovers`, body: [] },
      );
      return win;
    };
    const askToPrint = async () => {
      renderPage(<ShippingCenterPage />);
      await screen.findByText("Widget x2");
      fireEvent.click(screen.getAllByRole("checkbox")[1]);
      fireEvent.click(screen.getByRole("button", { name: "打印面单" }));
      const dialog = await lastDialog();
      expect(within(dialog).getByText(/产生真实的快递运单/)).toBeTruthy();
      return dialog;
    };
    const batched = () => calls.some((c) => c.path.endsWith("/labels/batch"));

    it("确认后打单并打开面单；取消则什么都不做", async () => {
      const win = pending({ success: true, packageNo: "PK1", trackingNo: "SF1" }, () =>
        batched() ? [{ packageNo: "PK1", direction: "OUTBOUND", bizNo: "DL1", status: "LABELED", items: [] }] : [],
      );
      fireEvent.click(within(await askToPrint()).getByRole("button", { name: /取\s*消/ }));
      expect(batched()).toBe(false);
      fireEvent.click(screen.getByText("打印面单").closest("button")!);
      await waitFor(() => expect(screen.getAllByRole("button", { name: "生成并打印", hidden: true }).length).toBeGreaterThan(0));
      fireEvent.click(screen.getAllByRole("button", { name: "生成并打印", hidden: true }).at(-1)!);
      await waitFor(() => expect(win.location.href).toContain("/fulfillment/label-batches/LB1"));
      expect(calls.find((c) => c.path.endsWith("/labels/batch"))!.body).toEqual({ deliveryNos: ["DL1"], overrides: [] });
      expect(calls.find((c) => c.path.endsWith("/labels/merge"))!.body).toEqual({ packageNos: ["PK1"], content: "LABEL" });
      expect(win.close).not.toHaveBeenCalled();
      expect(await screen.findByText(/DL1：已打单 SF1/)).toBeTruthy();
    });

    it("打单失败：显示原因，不打印，关掉新窗口", async () => {
      const win = pending({ success: false, failReason: "ADDRESS_INVALID" }, () => []);
      fireEvent.click(within(await askToPrint()).getByRole("button", { name: "生成并打印" }));
      expect(await screen.findByText(/DL1：地址无效/)).toBeTruthy();
      await waitFor(() => expect(win.close).toHaveBeenCalled());
      expect(calls.some((c) => c.path.endsWith("/labels/merge"))).toBe(false);
    });
  });

  it("自动打单开关：开启要确认，保存时保留其他设置；没有设置权限不显示；页签显示待出库数量（cn-#164）", async () => {
    const setting = { autoLabelEnabled: false, coolingMinutes: 30, labelMode: "PER_ORDER", shipTrigger: "SCAN", showTrackingBeforePickup: true, courierPickupEnabled: false, version: 3 };
    const routes = (permissions: string[]) =>
      serve(
        { path: "/api/admin/v1/session", body: { staffId: "9", permissions } },
        { method: "PUT", path: `${base}/settings`, status: 204 },
        { path: `${base}/settings`, body: setting },
        { path: `${base}/deliveries`, body: page([row()]) },
        { path: `${base}/handovers`, body: [] },
      );
    routes(["fulfillment:ship"]);
    renderPage(<ShippingCenterPage />);
    expect(await screen.findByRole("button", { name: "登记预计发货日" })).toBeTruthy();
    expect(screen.queryByRole("switch", { name: "自动打单" })).toBeNull();
    expect(await screen.findByRole("tab", { name: "已打单待出库（1）" })).toBeTruthy();
    cleanup();
    vi.unstubAllGlobals();

    routes(["fulfillment:ship", "fulfillment:setting"]);
    renderPage(<ShippingCenterPage />);
    fireEvent.click(await screen.findByRole("switch", { name: "自动打单" }));
    const dialog = await lastDialog();
    expect(within(dialog).getByText(/过了 30 分钟冷静期后由系统自动向快递公司下单/)).toBeTruthy();
    expect(calls.some((c) => c.method === "PUT")).toBe(false);
    fireEvent.click(within(dialog).getByRole("button", { name: /^开\s*启$/ }));
    await waitFor(() => expect(calls.find((c) => c.method === "PUT")?.body).toEqual({ ...setting, autoLabelEnabled: true }));
  });

  it("扫码出库：回车提交（扫码枪），显示结果与错误并清空输入", async () => {
    serve(
      { method: "POST", path: `${base}/outbound/scan`, body: { packageNo: "PK1", deliveryNo: "DL1", orderNo: "O1", deliveryStatus: "SHIPPED", allShipped: true } },
      { path: `${base}/deliveries`, body: page([]) },
      { path: `${base}/handovers`, body: [] },
    );
    renderPage(<ShippingCenterPage />);
    const input = screen.getByLabelText("扫描运单号") as HTMLInputElement;
    fireEvent.change(input, { target: { value: " 9400111 " } });
    fireEvent.keyDown(input, { key: "Enter", code: "Enter", keyCode: 13 });
    fireEvent.keyUp(input, { key: "Enter", code: "Enter", keyCode: 13 });
    expect(await screen.findByText(/9400111 → DL1 已发货（子单已全部发出）/)).toBeTruthy();
    expect(calls.find((c) => c.path.endsWith("/outbound/scan"))!.body).toEqual({ trackingNo: "9400111" });
    await waitFor(() => expect(input.value).toBe(""));

    vi.unstubAllGlobals();
    serve(
      { method: "POST", path: `${base}/outbound/scan`, status: 404, body: { code: "FUL_TRACKING_NOT_FOUND", message: "No package matches this tracking number." } },
      { path: `${base}/deliveries`, body: page([]) },
      { path: `${base}/handovers`, body: [] },
    );
    fireEvent.change(input, { target: { value: "NOPE" } });
    fireEvent.keyDown(input, { key: "Enter", code: "Enter", keyCode: 13 });
    fireEvent.keyUp(input, { key: "Enter", code: "Enter", keyCode: 13 });
    expect(await screen.findByText(/NOPE：No package matches/)).toBeTruthy();
  });

  it("退回签收（变更 iteration-5 #747）：与扫码出库分开，明确提示已退回入库；重复扫描与非退回件给出提示", async () => {
    serve(
      { method: "POST", path: `${base}/return-to-sender/receive`, body: { packageNo: "PK1", deliveryNo: "DL1", orderNo: "O1", alreadyReceived: false } },
      { path: "/api/admin/v1/session", body: { staffId: "9", permissions: ["fulfillment:ship"] } },
      { path: `${base}/deliveries`, body: page([]) },
      { path: `${base}/handovers`, body: [] },
    );
    renderPage(<ShippingCenterPage />);
    const input = (await screen.findByLabelText("扫描退回包裹运单号")) as HTMLInputElement;
    fireEvent.change(input, { target: { value: " 9400111 " } });
    fireEvent.keyDown(input, { key: "Enter", code: "Enter", keyCode: 13 });
    fireEvent.keyUp(input, { key: "Enter", code: "Enter", keyCode: 13 });
    expect(await screen.findByText(/9400111 已退回入库（子单 O1），已交售后/)).toBeTruthy();
    expect(calls.find((c) => c.path.endsWith("/return-to-sender/receive"))!.body).toEqual({ trackingNo: "9400111" });
    expect(calls.some((c) => c.path.endsWith("/outbound/scan"))).toBe(false);
    await waitFor(() => expect(input.value).toBe(""));

    vi.unstubAllGlobals();
    serve(
      { method: "POST", path: `${base}/return-to-sender/receive`, body: { packageNo: "PK1", deliveryNo: "DL1", orderNo: "O1", alreadyReceived: true } },
      { path: "/api/admin/v1/session", body: { staffId: "9", permissions: ["fulfillment:ship"] } },
      { path: `${base}/deliveries`, body: page([]) },
      { path: `${base}/handovers`, body: [] },
    );
    fireEvent.change(input, { target: { value: "9400111" } });
    fireEvent.keyDown(input, { key: "Enter", code: "Enter", keyCode: 13 });
    fireEvent.keyUp(input, { key: "Enter", code: "Enter", keyCode: 13 });
    expect(await screen.findByText(/9400111 已登记过退回入库，未重复处理/)).toBeTruthy();

    vi.unstubAllGlobals();
    serve(
      { method: "POST", path: `${base}/return-to-sender/receive`, status: 409, body: { code: "FUL_STATE_INVALID", message: "This package isn't being returned to sender." } },
      { path: "/api/admin/v1/session", body: { staffId: "9", permissions: ["fulfillment:ship"] } },
      { path: `${base}/deliveries`, body: page([]) },
      { path: `${base}/handovers`, body: [] },
    );
    fireEvent.change(input, { target: { value: "9400222" } });
    fireEvent.keyDown(input, { key: "Enter", code: "Enter", keyCode: 13 });
    fireEvent.keyUp(input, { key: "Enter", code: "Enter", keyCode: 13 });
    expect(await screen.findByText(/9400222：This package isn't being returned/)).toBeTruthy();
  });

  it("仓库没有风控复核权限：不显示复核通过；有 fulfillment:ship 时可登记预计发货日（变更 iteration-5 #322、#324）", async () => {
    serve(
      { method: "POST", path: `${base}/deliveries/DL1/ship-by`, status: 204 },
      { path: "/api/admin/v1/session", body: { staffId: "9", permissions: ["fulfillment:ship"] } },
      { path: `${base}/deliveries`, body: page([row()]) },
      { path: `${base}/handovers`, body: [] },
    );
    renderPage(<ShippingCenterPage />);
    fireEvent.click(await screen.findByRole("button", { name: "登记预计发货日" }));
    expect(screen.queryByRole("button", { name: "复核通过" })).toBeNull();
    const dialog = await lastDialog();
    fireEvent.change(within(dialog).getByLabelText("预计发货日"), { target: { value: "2026-12-20" } });
    fireEvent.click(within(dialog).getByRole("button", { name: /登\s*记/ }));
    await waitFor(() => {
      const c = calls.find((x) => x.path.endsWith("/deliveries/DL1/ship-by"));
      expect(c?.body).toMatchObject({ newShipBy: "2026-12-20" });
    });
  });

  it("生成交接单、风控复核、导入运单号", async () => {
    serve(
      { path: "/api/admin/v1/session", body: { staffId: "1", permissions: ["*"] } },
      { method: "POST", path: `${base}/handovers`, body: { batchNo: "HB9", carrierCode: "USPS", packageCount: 2 } },
      { path: "/api/admin/v1/inventory/warehouses", body: [
        { warehouseId: "2133727219455889410", code: "SF1", status: "ACTIVE", type: "SELF_OPERATED", isDefault: false },
        { warehouseId: "2133727219455889411", code: "OAK1", status: "ACTIVE", type: "SELF_OPERATED", isDefault: true },
        { warehouseId: "9", code: "SUP1", status: "ACTIVE", type: "SUPPLIER", isDefault: false },
      ] },
      { method: "POST", path: `${base}/deliveries/DL1/risk-release`, status: 204 },
      { method: "POST", path: `${base}/tracking-imports`, body: { succeeded: 1, failed: 1, errors: [{ rowNo: 3, deliveryNo: "DL9", code: "TRACKING_REUSED" }] } },
      { path: `${base}/deliveries`, body: page([row({ addressChanged: true, sellerName: "测试商家" })]) },
      { path: `${base}/handovers`, body: [] },
    );
    renderPage(<ShippingCenterPage />);
    await screen.findByText("Widget x2");
    // 交接仓缺省“全部仓”，逐仓生成（不再写死 id 1）；供应商虚拟仓不交接
    await screen.findByText("全部仓");
    await waitFor(() => expect((screen.getByRole("button", { name: "生成交接单" }) as HTMLButtonElement).disabled).toBe(false));
    fireEvent.click(screen.getByRole("button", { name: "生成交接单" }));
    await waitFor(() =>
      expect(calls.filter((c) => c.method === "POST" && c.path.endsWith("/handovers")).map((c) => c.body)).toEqual([
        { warehouseId: "2133727219455889410", carrierCode: "USPS" },
        { warehouseId: "2133727219455889411", carrierCode: "USPS" },
      ]),
    );
    fireEvent.click(screen.getByRole("tab", { name: "待复核（改地址 / 测试单）" }));
    expect(await screen.findByText("测试商家")).toBeTruthy();
    expect(screen.queryByRole("button", { name: "登记预计发货日" })).toBeNull();
    fireEvent.click(await screen.findByRole("button", { name: "复核通过" }));
    await waitFor(() => expect(calls.some((c) => c.path.endsWith("/risk-release"))).toBe(true));
    fireEvent.click(screen.getByRole("button", { name: "导入运单号" }));
    const dialog = await lastDialog();
    fireEvent.change(within(dialog).getByLabelText("CSV 内容"), { target: { value: "DL1,USPS,9400,1,1" } });
    fireEvent.click(within(dialog).getByRole("button", { name: /导\s*入/ }));
    await waitFor(() => expect(calls.some((c) => c.path.endsWith("/tracking-imports"))).toBe(true));
    expect(await screen.findByText(/DL9：TRACKING_REUSED/)).toBeTruthy();
  });

  it("中国站：交接承运商取本站字典（不含“其他”），缺省第一项（cn-trial 走查 #24）", async () => {
    serve(
      { path: "/api/admin/v1/session", body: { staffId: "1", permissions: ["*"], siteCountry: "CN" } },
      { method: "POST", path: `${base}/handovers`, body: { batchNo: "HB9", carrierCode: "SF", packageCount: 1 } },
      { path: "/api/admin/v1/inventory/warehouses", body: [{ warehouseId: "77", code: "SH1", status: "ACTIVE", type: "SELF_OPERATED", isDefault: true }] },
      { path: `${base}/carriers`, body: [
        { carrierCode: "SF", name: "顺丰速运", requireNameAndUrl: false },
        { carrierCode: "OTHER", name: "其他", requireNameAndUrl: true },
      ] },
      { path: `${base}/deliveries`, body: page([row()]) },
      { path: `${base}/handovers`, body: [] },
    );
    renderPage(<ShippingCenterPage />);
    await screen.findByText("Widget x2");
    await screen.findByText("顺丰速运");
    await waitFor(() => expect((screen.getByRole("button", { name: "生成交接单" }) as HTMLButtonElement).disabled).toBe(false));
    fireEvent.click(screen.getByRole("button", { name: "生成交接单" }));
    await waitFor(() => expect(calls.find((c) => c.method === "POST" && c.path.endsWith("/handovers"))!.body).toEqual({ warehouseId: "77", carrierCode: "SF" }));
  });

  it("平台配送：待打单的可录运单号，已打单的不给（变更 iteration-5 #1053）", async () => {
    serve(
      { path: "/api/admin/v1/session", body: { staffId: "9", permissions: ["fulfillment:ship"] } },
      { method: "POST", path: `${base}/deliveries/DL1/ship`, body: { deliveryNo: "DL1", status: "SHIPPED", packageNos: ["PK1"], allShipped: true } },
      { path: `${base}/carriers`, body: [{ carrierCode: "USPS", name: "USPS", requireNameAndUrl: false }] },
      { path: `${base}/deliveries`, body: page([row(), row({ deliveryNo: "DL2", status: "LABELED" })]) },
      { path: `${base}/handovers`, body: [] },
    );
    renderPage(<ShippingCenterPage />);
    const buttons = await screen.findAllByRole("button", { name: "录运单号" });
    expect(buttons).toHaveLength(1);
    fireEvent.click(buttons[0]);
    const dialog = await lastDialog();
    expect(within(dialog).getByText(/系统不再为它购买面单/)).toBeTruthy();
    fireEvent.change(within(dialog).getByLabelText("运单号"), { target: { value: "9400111111111111111111" } });
    fireEvent.click(within(dialog).getByRole("button", { name: "确认发货" }));
    await waitFor(() =>
      expect(calls.find((c) => c.path.endsWith("/DL1/ship"))?.body).toMatchObject({
        addressVersion: 1,
        packages: [{ carrierCode: "USPS", trackingNo: "9400111111111111111111" }],
      }),
    );
  });

  it("商家配送发货弹窗：OTHER 须填名称与链接，带地址版本提交", async () => {
    serve(
      { method: "POST", path: `${base}/deliveries/DL5/ship`, body: { deliveryNo: "DL5", status: "SHIPPED", packageNos: ["PK5"], allShipped: true } },
      { path: `${base}/carriers`, body: [
        { carrierCode: "USPS", name: "USPS", requireNameAndUrl: false },
        { carrierCode: "OTHER", name: "Other carrier", requireNameAndUrl: true },
      ] },
      { path: `${base}/deliveries`, body: page([row({ deliveryNo: "DL5", deliveryBy: "SELLER", status: "PENDING_SELLER_SHIP", addressVersion: 3, addressChanged: true })]) },
      { path: `${base}/handovers`, body: [] },
    );
    renderPage(<ShippingCenterPage />);
    fireEvent.click(screen.getByRole("tab", { name: "商家配送 · 待发货" }));
    fireEvent.click(await screen.findByRole("button", { name: /^发\s*货$/ }));
    const dialog = await lastDialog();
    expect(within(dialog).getByText("买家改过收货地址，请按最新地址发货")).toBeTruthy();
    fireEvent.change(within(dialog).getByLabelText("运单号"), { target: { value: "9400111111111111111111" } });
    fireEvent.click(within(dialog).getByRole("button", { name: "确认发货" }));
    await waitFor(() => expect(calls.some((c) => c.path.endsWith("/DL5/ship"))).toBe(true));
    expect(calls.find((c) => c.path.endsWith("/DL5/ship"))!.body).toMatchObject({
      addressVersion: 3,
      packages: [{ carrierCode: "USPS", trackingNo: "9400111111111111111111" }],
    });
  });
});
