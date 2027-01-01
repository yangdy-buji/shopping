import { cleanup, fireEvent, screen, waitFor, within } from "@testing-library/react";
import dayjs from "dayjs";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { calls, lastDialog, renderPage, serve } from "../../test-utils";
import { toHoursRows, toStoreHours } from "./StoreHoursFields";
import { tiersError, toInstant, toInstantForm } from "./StoreInstantFields";
import { parseLocation } from "./StorePlaceFields";
import { StoresPage } from "./StoresPage";

const base = "/api/admin/v1/merchant/stores";
const session = { path: "/api/admin/v1/session", body: { staffId: "1", permissions: ["merchant:store"], siteCountry: "CN" } };
const hours = { weekly: { MONDAY: [{ open: "09:00", close: "18:00" }], TUESDAY: [{ open: "09:00", close: "18:00" }] }, closedDates: ["2027-02-06"] };
const store = {
  id: "9", name: "余杭店", address: "文一西路 1 号", city: "杭州市", state: "浙江省", district: "余杭区", regionCode: "330110", zip: "",
  phone: "0571-1", timezone: "Asia/Shanghai", status: "ACTIVE", version: 3,
  pickup: { enabled: true, selfServiceEnabled: true, warehouseId: "77", businessHours: hours, staffedHours: { weekly: {}, closedDates: [] }, prepMinutes: 120,
    longitude: "119.978000", latitude: "30.247000",
    photos: [{ key: "product/2026/12/1.jpg", url: "https://static.example/1.jpg" }, { key: "product/2026/12/2.jpg", url: "https://static.example/2.jpg" }] },
};

describe("中国站门店：到店自提设置（cn-#144）", () => {
  beforeEach(() => {
    calls.length = 0;
  });
  afterEach(() => {
    cleanup();
    vi.unstubAllGlobals();
  });

  it("起止时间相同的日子合并成一行，保存时再按天展开", () => {
    const rows = toHoursRows(hours);
    expect(rows).toEqual([{ days: ["MONDAY", "TUESDAY"], open: "09:00", close: "18:00" }]);
    expect(toStoreHours(rows, [dayjs("2027-02-06")])).toEqual(hours);
    expect(toStoreHours([{ days: ["MONDAY"], open: "09:00", close: "12:00" }, { days: ["MONDAY"], open: "13:00", close: "18:00" }]).weekly?.MONDAY).toHaveLength(2);
  });

  it("列表显示中国地址和自提方式；编辑后原样带回自提设置与版本号", async () => {
    serve(
      session,
      { method: "PUT", path: `${base}/9`, body: store },
      { path: `${base}/pickup-warehouses`, body: [{ warehouseId: "77", code: "HZSF01", name: "余杭发货点", address: "杭州市" }] },
      { path: base, body: [store] },
      { path: "/api/admin/v1/geo/regions", body: [] },
    );
    renderPage(<StoresPage />);
    expect(await screen.findByText("浙江省杭州市余杭区文一西路 1 号")).toBeTruthy();
    expect(screen.getByText("店员 + 自助")).toBeTruthy();
    fireEvent.click(screen.getByRole("button", { name: /编\s*辑/ }));
    const dialog = await lastDialog();
    expect(within(dialog).queryByLabelText("州")).toBeNull();
    // 关掉自提：相关字段收起，但填过的值仍保留
    fireEvent.click(within(dialog).getByRole("switch", { name: "开通到店自提" }));
    await waitFor(() => expect(within(dialog).queryByRole("switch", { name: "允许买家自助扫码取件" })).toBeNull());
    fireEvent.click(within(dialog).getByRole("button", { name: /OK|确定|确 定/ }));
    await waitFor(() => expect(calls.some((c) => c.method === "PUT")).toBe(true));
    expect(calls.find((c) => c.method === "PUT")?.body).toMatchObject({
      regionCode: "330110", phone: "0571-1", version: 3,
      pickup: { enabled: false, selfServiceEnabled: false, warehouseId: "77", businessHours: hours, prepMinutes: 120 },
    });
  });

  it("即时配送：公里和元换算成米和两位小数，空行不存；距离从近到远、远的不便宜（cn-#170）", () => {
    const saved = { enabled: true, tiers: [{ maxMeters: 3000, fee: "5.00" }, { maxMeters: 8500, fee: "8.50" }], minAmount: "30.00", prepMinutes: 20 };
    expect(toInstant(toInstantForm(saved))).toEqual(saved);
    expect(toInstant(toInstantForm(undefined))).toEqual({ enabled: false, tiers: [], minAmount: undefined, prepMinutes: undefined });
    expect(tiersError([{ km: 3, fee: 5 }, { km: 8, fee: 5 }])).toBeNull();
    for (const bad of [undefined, [{}], [{ km: 8, fee: 5 }, { km: 3, fee: 8 }], [{ km: 3, fee: 8 }, { km: 8, fee: 5 }]]) expect(tiersError(bad)).toBeTruthy();
  });

  it("只开即时配送也要选发货点，保存时带上分档配送费（cn-#170）", async () => {
    const off = { ...store, pickup: { ...store.pickup, enabled: false, selfServiceEnabled: false }, instant: { enabled: true, tiers: [{ maxMeters: 3000, fee: "5.00" }] } };
    serve(
      session,
      { method: "PUT", path: `${base}/9`, body: off },
      { path: `${base}/pickup-warehouses`, body: [{ warehouseId: "77", code: "HZSF01", name: "余杭发货点", address: "杭州市" }] },
      { path: base, body: [off] },
      { path: "/api/admin/v1/geo/regions", body: [] },
    );
    renderPage(<StoresPage />);
    expect(await screen.findByText("已开通")).toBeTruthy();
    fireEvent.click(screen.getByRole("button", { name: /编\s*辑/ }));
    const dialog = await lastDialog();
    expect(within(dialog).getByLabelText("关联发货点")).toBeTruthy();
    fireEvent.change(within(dialog).getByLabelText("第 1 档配送费（元）"), { target: { value: "6.5" } });
    fireEvent.click(within(dialog).getByRole("button", { name: /OK|确定|确 定/ }));
    await waitFor(() => expect(calls.some((c) => c.method === "PUT")).toBe(true));
    expect(calls.find((c) => c.method === "PUT")?.body).toMatchObject({
      pickup: { enabled: false, warehouseId: "77" },
      instant: { enabled: true, tiers: [{ maxMeters: 3000, fee: "6.50" }] },
    });
  });

  it("坐标认中英文逗号，填反或缺一半不收（cn-#151）", () => {
    expect(parseLocation("119.978， 30.247")).toEqual({ longitude: "119.978", latitude: "30.247" });
    for (const v of ["30.247,119.978", "119.978", "abc", "", undefined]) expect(parseLocation(v)).toBeNull();
  });

  it("把第二张照片设为门头照后，按新顺序保存，坐标原样带回（cn-#151）", async () => {
    serve(
      session,
      { method: "PUT", path: `${base}/9`, body: store },
      { path: `${base}/pickup-warehouses`, body: [{ warehouseId: "77", code: "HZSF01", name: "余杭发货点", address: "杭州市" }] },
      { path: base, body: [store] },
      { path: "/api/admin/v1/geo/regions", body: [] },
    );
    renderPage(<StoresPage />);
    fireEvent.click(await screen.findByRole("button", { name: /编\s*辑/ }));
    const dialog = await lastDialog();
    expect((within(dialog).getByLabelText("地图位置（经度,纬度）") as HTMLInputElement).value).toBe("119.978000,30.247000");
    expect(within(dialog).getByRole("link", { name: "在地图上核对这个点" }).getAttribute("href")).toContain("position=119.978000,30.247000");
    fireEvent.click(within(dialog).getByRole("button", { name: "设为门头照" }));
    fireEvent.click(within(dialog).getByRole("button", { name: /OK|确定|确 定/ }));
    await waitFor(() => expect(calls.some((c) => c.method === "PUT")).toBe(true));
    expect(calls.find((c) => c.method === "PUT")?.body).toMatchObject({
      pickup: { longitude: "119.978000", latitude: "30.247000", photos: [{ key: "product/2026/12/2.jpg" }, { key: "product/2026/12/1.jpg" }] },
    });
  });
});
