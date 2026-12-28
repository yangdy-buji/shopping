import { cleanup, fireEvent, screen, waitFor, within } from "@testing-library/react";
import dayjs from "dayjs";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { calls, lastDialog, renderPage, serve } from "../../test-utils";
import { toHoursRows, toStoreHours } from "./StoreHoursFields";
import { StoresPage } from "./StoresPage";

const base = "/api/admin/v1/merchant/stores";
const session = { path: "/api/admin/v1/session", body: { staffId: "1", permissions: ["merchant:store"], siteCountry: "CN" } };
const hours = { weekly: { MONDAY: [{ open: "09:00", close: "18:00" }], TUESDAY: [{ open: "09:00", close: "18:00" }] }, closedDates: ["2027-02-06"] };
const store = {
  id: "9", name: "余杭店", address: "文一西路 1 号", city: "杭州市", state: "浙江省", district: "余杭区", regionCode: "330110", zip: "",
  phone: "0571-1", timezone: "Asia/Shanghai", status: "ACTIVE", version: 3,
  pickup: { enabled: true, selfServiceEnabled: true, warehouseId: "77", businessHours: hours, staffedHours: { weekly: {}, closedDates: [] }, prepMinutes: 120 },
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
});
