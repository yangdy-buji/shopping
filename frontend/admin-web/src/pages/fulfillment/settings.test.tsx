import { cleanup, fireEvent, screen, waitFor, within } from "@testing-library/react";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { calls, lastDialog, renderPage, serve } from "../../test-utils";
import { ShippingSettingsPage, weightRange } from "./ShippingSettingsPage";

const setting = { autoLabelEnabled: true, coolingMinutes: 30, labelMode: "PER_ORDER", shipTrigger: "SCAN", showTrackingBeforePickup: true, version: 3 };
const rules = {
  version: 5,
  rules: [
    { direction: "OUTBOUND", priority: 10, weightMinOz: "0", weightMaxOz: "16", candidateServices: ["USPS_GROUND_ADVANTAGE"], strategy: "FIXED", maxTransitDays: null, enabled: true },
    { direction: "RETURN", priority: 10, weightMinOz: "0", weightMaxOz: null, candidateServices: ["UPS_GROUND"], strategy: "FIXED", enabled: true },
  ],
};
const presets = [{ code: "BOX_S", name: "Small", lengthIn: "9", widthIn: "6", heightIn: "3", tareWeightOz: "3", maxWeightOz: "160", enabled: true }];

function routes(over: Parameters<typeof serve> = []) {
  serve(
    ...over,
    { method: "PUT", path: "/api/admin/v1/fulfillment/settings/rules", status: 204 },
    { method: "PUT", path: "/api/admin/v1/fulfillment/settings/packaging-presets", status: 204 },
    { method: "PUT", path: "/api/admin/v1/fulfillment/settings", status: 204 },
    { path: "/api/admin/v1/fulfillment/settings/logistics-provider", body: { providers: [{ code: "easypost", current: true, selectable: true }], version: 0 } },
    { path: "/api/admin/v1/fulfillment/settings/rules", body: rules },
    { path: "/api/admin/v1/fulfillment/settings/packaging-presets", body: presets },
    { path: "/api/admin/v1/fulfillment/settings", body: setting },
  );
}

beforeEach(() => {
  calls.length = 0;
});
afterEach(() => {
  cleanup();
  vi.unstubAllGlobals();
});

describe("物流与发货设置（管理后台 #8，变更 iteration-4 #388）", () => {
  it("发货设置：读取、修改冷静期后带 version 保存；地址与截单链接到仓库管理", async () => {
    routes();
    renderPage(<ShippingSettingsPage />);
    const cooling = (await screen.findByLabelText("冷静期")) as HTMLInputElement;
    await waitFor(() => expect(cooling.value).toBe("30"));
    expect(screen.getByRole("link", { name: "仓库管理" }).getAttribute("href")).toBe("/warehouses");
    fireEvent.change(cooling, { target: { value: "45" } });
    fireEvent.click(screen.getByLabelText("按揽收截单批量打单"));
    fireEvent.click(screen.getByRole("button", { name: "保存设置" }));
    await waitFor(() => expect(calls.some((c) => c.method === "PUT")).toBe(true));
    expect(calls.find((c) => c.method === "PUT")?.body).toMatchObject({ coolingMinutes: 45, labelMode: "BATCH_AT_CUTOFF", version: 3 });
  });

  it("冷静期超出 0–1440：显示校验错误、不保存，也不静默改成上限（变更 iteration-5 #793）", async () => {
    routes();
    renderPage(<ShippingSettingsPage />);
    const cooling = (await screen.findByLabelText("冷静期")) as HTMLInputElement;
    await waitFor(() => expect(cooling.value).toBe("30"));
    for (const value of ["2000", "-5"]) {
      fireEvent.change(cooling, { target: { value } });
      fireEvent.blur(cooling);
      fireEvent.click(screen.getByRole("button", { name: "保存设置" }));
      expect(await screen.findByText("0–1440 分钟")).toBeTruthy();
      expect(cooling.value).toBe(value);
    }
    expect(calls.some((c) => c.method === "PUT")).toBe(false);
    fireEvent.change(cooling, { target: { value: "1440" } });
    fireEvent.blur(cooling);
    fireEvent.click(screen.getByRole("button", { name: "保存设置" }));
    await waitFor(() => expect(calls.some((c) => c.method === "PUT")).toBe(true));
    expect(calls.find((c) => c.method === "PUT")?.body).toMatchObject({ coolingMinutes: 1440 });
  });

  it("打单时通知快递员上门取件：只在中国站显示，勾选后随设置保存（cn-#119）", async () => {
    routes();
    renderPage(<ShippingSettingsPage />);
    await screen.findByLabelText("冷静期");
    expect(screen.queryByLabelText("打单时通知快递员上门取件")).toBeNull();
    cleanup();
    routes([{ path: "/api/admin/v1/session", body: { staffId: "1", permissions: ["fulfillment:setting"], siteCountry: "CN" } }]);
    renderPage(<ShippingSettingsPage />);
    const pickup = (await screen.findByLabelText("打单时通知快递员上门取件")) as HTMLInputElement;
    await waitFor(() => expect((screen.getByLabelText("冷静期") as HTMLInputElement).value).toBe("30"));
    expect(pickup.checked).toBe(false);
    fireEvent.click(pickup);
    fireEvent.click(screen.getByRole("button", { name: "保存设置" }));
    await waitFor(() => expect(calls.some((c) => c.method === "PUT")).toBe(true));
    expect(calls.find((c) => c.method === "PUT")?.body).toMatchObject({ courierPickupEnabled: true, version: 3 });
  });

  it("当前物流提供方：只启用一家时不显示；能力不全的不能选；切换要确认并带 version（cn-#126）", async () => {
    const path = "/api/admin/v1/fulfillment/settings/logistics-provider";
    const kdniao = { code: "kdniao", current: true, selectable: true };
    routes();
    renderPage(<ShippingSettingsPage />);
    await screen.findByLabelText("冷静期");
    expect(screen.queryByText("当前物流提供方")).toBeNull();
    cleanup();

    routes([{ path, body: { providers: [kdniao, { code: "sf", current: false, selectable: false, reason: "MISSING_CAPABILITY" }], version: 4 } }]);
    renderPage(<ShippingSettingsPage />);
    expect(((await screen.findByLabelText(/顺丰开放平台/)) as HTMLInputElement).disabled).toBe(true);
    expect(screen.getByText("（还不能打单或查轨迹）")).toBeTruthy();
    expect((screen.getByRole("button", { name: /^切\s*换$/ }) as HTMLButtonElement).disabled).toBe(true);
    cleanup();

    routes([
      { method: "PUT", path, status: 204 },
      { path, body: { providers: [kdniao, { code: "sf", current: false, selectable: true }], version: 4 } },
    ]);
    renderPage(<ShippingSettingsPage />);
    fireEvent.click(await screen.findByLabelText(/顺丰开放平台/));
    fireEvent.click(screen.getByRole("button", { name: /^切\s*换$/ }));
    expect(calls.some((c) => c.method === "PUT")).toBe(false);
    fireEvent.click(await screen.findByRole("button", { name: "确认切换" }));
    await waitFor(() => expect(calls.some((c) => c.method === "PUT")).toBe(true));
    expect(calls.find((c) => c.method === "PUT")).toMatchObject({ path, body: { code: "sf", version: 4 } });
  });

  it("保存冲突提示", async () => {
    routes([{ method: "PUT", path: "/api/admin/v1/fulfillment/settings", status: 409, body: { code: "FUL_SETTING_CONFLICT", message: "Settings were changed by someone else." } }]);
    renderPage(<ShippingSettingsPage />);
    await waitFor(() => expect((screen.getByLabelText("冷静期") as HTMLInputElement).value).toBe("30"));
    fireEvent.click(screen.getByRole("button", { name: "保存设置" }));
    expect(await screen.findByText("Settings were changed by someone else.")).toBeTruthy();
  });

  it("规则：编辑、删除、新增后整组保存", async () => {
    routes();
    renderPage(<ShippingSettingsPage />);
    fireEvent.click(await screen.findByRole("tab", { name: "承运商与服务规则" }));
    expect(await screen.findByText("0 – 16 oz")).toBeTruthy();
    expect(screen.getByText("退货")).toBeTruthy();
    fireEvent.click(screen.getAllByRole("button", { name: /编\s*辑/ })[0]);
    const dialog = await lastDialog();
    fireEvent.change(within(dialog).getByLabelText("最大重量"), { target: { value: "20" } });
    fireEvent.change(within(dialog).getByLabelText("最长在途天数"), { target: { value: "5" } });
    fireEvent.click(within(dialog).getByRole("button", { name: /确\s*定|OK/ }));
    expect(await screen.findByText("0 – 20 oz")).toBeTruthy();
    fireEvent.click(screen.getByRole("button", { name: "保存规则" }));
    await waitFor(() => expect(calls.some((c) => c.method === "PUT" && c.path.endsWith("/rules"))).toBe(true));
    const body = calls.find((c) => c.method === "PUT" && c.path.endsWith("/rules"))?.body as { rules: { weightMaxOz: string | null; maxTransitDays: number | null }[]; version: number };
    expect(body.version).toBe(5);
    expect(body.rules[0]).toMatchObject({ weightMaxOz: "20", maxTransitDays: 5 });
    expect(body.rules[1].weightMaxOz).toBeNull();
  });

  it("箱规：新增并保存；必填校验", async () => {
    routes();
    renderPage(<ShippingSettingsPage />);
    fireEvent.click(await screen.findByRole("tab", { name: "常用箱规" }));
    expect(await screen.findByText("9 × 6 × 3")).toBeTruthy();
    fireEvent.click(screen.getByRole("button", { name: "新增箱规" }));
    const dialog = await lastDialog();
    fireEvent.click(within(dialog).getByRole("button", { name: /确\s*定|OK/ }));
    expect(await within(dialog).findByText("请输入编码")).toBeTruthy();
    for (const [label, value] of [
      ["箱规编码", "BOX_T"],
      ["箱规名称", "Tube"],
      ["长", "30"],
      ["宽", "4"],
      ["高", "4"],
      ["皮重", "5"],
      ["最大装载", "320"],
    ]) {
      fireEvent.change(within(dialog).getByLabelText(label), { target: { value } });
    }
    fireEvent.click(within(dialog).getByRole("button", { name: /确\s*定|OK/ }));
    expect(await screen.findByText("30 × 4 × 4")).toBeTruthy();
    fireEvent.click(screen.getByRole("button", { name: "保存箱规" }));
    await waitFor(() => expect(calls.some((c) => c.method === "PUT" && c.path.endsWith("/packaging-presets"))).toBe(true));
    expect(calls.find((c) => c.method === "PUT" && c.path.endsWith("/packaging-presets"))?.body).toHaveLength(2);
  });

  it("重量区间格式", () => {
    expect(weightRange({ weightMinOz: null, weightMaxOz: null })).toBe("0 – ∞ oz");
  });
});
