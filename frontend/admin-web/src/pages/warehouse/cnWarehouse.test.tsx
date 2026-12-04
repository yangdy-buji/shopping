import { cleanup, fireEvent, screen, waitFor, within } from "@testing-library/react";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { regionParents } from "../../ChinaRegionSelect";
import { kgToOz, ozToKg } from "../../site";
import { calls, lastDialog, renderPage, serve } from "../../test-utils";
import { FreightTemplatesPage, toRows, toRules } from "../fulfillment/FreightTemplatesPage";
import { WarehousesPage } from "./WarehousesPage";

const session = { path: "/api/admin/v1/session", body: { staffId: "1", permissions: ["inventory:warehouse"], siteCountry: "CN" } };
const provinces = {
  path: "/api/admin/v1/geo/regions",
  body: [
    { code: "330000", name: "浙江省", level: 1, leaf: false },
    { code: "540000", name: "西藏自治区", level: 1, leaf: false },
    { code: "650000", name: "新疆维吾尔自治区", level: 1, leaf: false },
  ],
};
const cny = (amount: string) => ({ amount, currency: "CNY" });
const hz = {
  warehouseId: "7", code: "HZ1", name: "杭州仓", type: "SELF_OPERATED", operatorType: "PLATFORM", state: "浙江省", city: "杭州市",
  postalCode: "", timezone: "Asia/Shanghai", cutoffTime: "16:00:00", handlingDays: 1, isDefault: true, status: "ACTIVE", priority: 100, capabilities: [], version: 0,
};

describe("中国站后台：公斤、省份与仓库发货（C4-2d2）", () => {
  beforeEach(() => {
    calls.length = 0;
  });
  afterEach(() => {
    cleanup();
    vi.unstubAllGlobals();
  });

  it("公斤与盎司按 Units 换算，区划代码推出省市两级", () => {
    expect(kgToOz("1")).toBe("35.27");
    expect(kgToOz("0.5")).toBe("17.64");
    expect(ozToKg("35.27")).toBe("1");
    expect(ozToKg("16")).toBe("0.454");
    expect(kgToOz("")).toBe("");
    expect(ozToKg(undefined)).toBeUndefined();
    expect(regionParents("330106")).toEqual({ province: "330000", city: "330100" });
    expect(regionParents("441900")).toEqual({ province: "440000", city: "441900" });
    expect(regionParents("33")).toEqual({});
  });

  it("运费规则：中国站按公斤录入、省份代码、人民币；读回时换回公斤", () => {
    const rules = toRules(
      [
        { serviceLevel: "STANDARD", regionType: "PROVINCE", provinceCodes: ["54", "65"], firstUnit: "1", firstFee: "20", additionalUnit: "1", additionalFee: "10" },
        { serviceLevel: "STANDARD", regionType: "ALL", firstUnit: "1", firstFee: "10" },
      ],
      { china: true, chargeMode: "BY_WEIGHT" },
    );
    expect(rules[0]).toEqual({
      serviceLevel: "STANDARD", regionType: "PROVINCE", regionCodes: ["54", "65"], undeliverable: false, firstUnit: "35.27", firstFee: cny("20"),
      additionalUnit: "35.27", additionalFee: cny("10"), priority: 1,
    });
    expect(rules[1]).toMatchObject({ regionCodes: undefined, firstUnit: "35.27", additionalUnit: "0" });
    // 按件数不换算
    expect(toRules([{ serviceLevel: "STANDARD", regionType: "ALL", firstUnit: "2" }], { china: true, chargeMode: "BY_QUANTITY" })[0].firstUnit).toBe("2");
    expect(toRows(rules, { china: true, chargeMode: "BY_WEIGHT" })[0]).toMatchObject({ provinceCodes: ["54", "65"], firstUnit: "1", additionalUnit: "1", regionCodes: undefined });
  });

  it("运费模板列表在中国站显示省份名、公斤与 ¥，新建时提交人民币与盎司", async () => {
    const template = {
      templateId: "1", name: "普通快递", deliveryBy: "PLATFORM", chargeMode: "BY_WEIGHT", isDefault: true, status: "ACTIVE", version: 1,
      rules: [
        { serviceLevel: "STANDARD", regionType: "PROVINCE", regionCodes: ["54", "65"], undeliverable: false, firstUnit: "35.27", firstFee: cny("20.00"), additionalUnit: "35.27", additionalFee: cny("10.00"), priority: 1 },
        { serviceLevel: "STANDARD", regionType: "ALL", regionCodes: [], undeliverable: false, firstUnit: "35.27", firstFee: cny("10.00"), additionalUnit: "35.27", additionalFee: cny("5.00"), priority: 2 },
      ],
    };
    serve(
      session,
      provinces,
      { method: "POST", path: "/api/admin/v1/fulfillment/freight-templates", body: { templateId: "9" } },
      { path: "/api/admin/v1/fulfillment/freight-templates", body: [template] },
    );
    renderPage(<FreightTemplatesPage />);
    expect(await screen.findByText("标准 · 西藏自治区/新疆维吾尔自治区：首 1 kg ¥20.00，每续 1 kg 加 ¥10.00")).toBeTruthy();
    expect(screen.getByText("按重量（kg）")).toBeTruthy();

    fireEvent.click(screen.getByRole("button", { name: "新建模板" }));
    const dialog = await lastDialog();
    expect(within(dialog).getByText("首费 ¥")).toBeTruthy();
    expect(within(dialog).getByText("首重 kg")).toBeTruthy();
    fireEvent.change(within(dialog).getByLabelText("名称"), { target: { value: "顺丰" } });
    fireEvent.click(within(dialog).getByRole("button", { name: /保\s*存/ }));
    await waitFor(() => expect(calls.some((c) => c.method === "POST")).toBe(true));
    const body = calls.find((c) => c.method === "POST")!.body as { rules: { firstUnit: string; firstFee: { currency: string } }[] };
    expect(body.rules[0]).toMatchObject({ regionType: "ALL", firstUnit: "35.27", additionalUnit: "35.27", firstFee: cny("10.00"), additionalFee: cny("5.00") });
  });

  it("中国站仓库：列表显示省市、按钮换成省份时效；发货地址未登记时提示，保存带区划代码", async () => {
    serve(
      session,
      { method: "PUT", path: "/api/admin/v1/inventory/warehouses/7/ship-from", status: 204 },
      {
        path: "/api/admin/v1/inventory/warehouses/7/ship-from",
        body: {
          configured: false,
          address: undefined,
        },
      },
      { path: "/api/admin/v1/inventory/warehouses", body: [hz] },
    );
    renderPage(<WarehousesPage />);
    expect(await screen.findByText("浙江省杭州市")).toBeTruthy();
    expect(screen.queryByRole("button", { name: "配送区域" })).toBeNull();
    expect(screen.getByRole("button", { name: "省份时效" })).toBeTruthy();
    fireEvent.click(screen.getByRole("button", { name: "发货地址" }));
    const dialog = await lastDialog();
    expect(await within(dialog).findByText(/快递鸟电子面单需要寄件人姓名、手机号与省市区/)).toBeTruthy();
    fireEvent.change(within(dialog).getByLabelText("电话"), { target: { value: "0571-1234" } });
    fireEvent.click(within(dialog).getByRole("button", { name: /保\s*存/ }));
    expect(await within(dialog).findByText("请输入 11 位手机号")).toBeTruthy();
    expect(within(dialog).getByText("请选择到区县")).toBeTruthy();
    expect(calls.some((c) => c.method === "PUT")).toBe(false);
  });

  it("已登记的中国发货地址：保存时不传省市区名称（由服务端按区划回填）", async () => {
    serve(
      session,
      provinces,
      { method: "PUT", path: "/api/admin/v1/inventory/warehouses/7/ship-from", status: 204 },
      {
        path: "/api/admin/v1/inventory/warehouses/7/ship-from",
        body: {
          configured: true,
          address: { name: "张三", street1: "文三路 1 号", city: "杭州市", district: "西湖区", state: "浙江省", zip: "", country: "CN", regionCode: "330106", phone: "13800138000" },
        },
      },
      { path: "/api/admin/v1/inventory/warehouses", body: [hz] },
    );
    renderPage(<WarehousesPage />);
    await screen.findByText("HZ1");
    fireEvent.click(screen.getByRole("button", { name: "发货地址" }));
    const dialog = await lastDialog();
    await waitFor(() => expect((within(dialog).getByLabelText("联系人") as HTMLInputElement).value).toBe("张三"));
    fireEvent.click(within(dialog).getByRole("button", { name: /保\s*存/ }));
    await waitFor(() => expect(calls.some((c) => c.method === "PUT")).toBe(true));
    const body = calls.find((c) => c.method === "PUT")!.body as Record<string, unknown>;
    expect(body).toMatchObject({ name: "张三", country: "CN", regionCode: "330106", phone: "13800138000" });
    expect(body.state).toBeUndefined();
    expect(body.city).toBeUndefined();
  });

  it("省份时效：按省填天数，留空不保存，提交区划代码前两位", async () => {
    serve(
      session,
      provinces,
      { method: "PUT", path: "/api/admin/v1/inventory/warehouses/7/province-transit", status: 204 },
      { path: "/api/admin/v1/inventory/warehouses/7/province-transit", body: [{ provinceCode: "54", transitDays: 6 }] },
      { path: "/api/admin/v1/inventory/warehouses", body: [hz] },
    );
    renderPage(<WarehousesPage />);
    await screen.findByText("HZ1");
    fireEvent.click(screen.getByRole("button", { name: "省份时效" }));
    const dialog = await lastDialog();
    const zj = (await within(dialog).findByLabelText("浙江省时效")) as HTMLInputElement;
    expect((within(dialog).getByLabelText("西藏自治区时效") as HTMLInputElement).value).toBe("6");
    fireEvent.change(zj, { target: { value: "1" } });
    fireEvent.change(within(dialog).getByLabelText("西藏自治区时效"), { target: { value: "" } });
    fireEvent.click(within(dialog).getByRole("button", { name: /保\s*存/ }));
    await waitFor(() => expect(calls.some((c) => c.method === "PUT")).toBe(true));
    expect(calls.find((c) => c.method === "PUT")!.body).toEqual({ rows: [{ provinceCode: "33", transitDays: 1 }] });
  });
});
