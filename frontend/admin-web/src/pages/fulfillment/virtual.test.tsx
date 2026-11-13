import { cleanup, fireEvent, screen, waitFor, within } from "@testing-library/react";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { calls, lastDialog, renderPage, serve } from "../../test-utils";
import { CredentialPoolPage } from "./CredentialPoolPage";
import { StoresPage } from "./StoresPage";
import { VoucherDeskPage } from "./VoucherDeskPage";
import { fromFulfillmentConfig, toFulfillmentConfig } from "../product/VirtualConfigFields";

beforeEach(() => {
  calls.length = 0;
});
afterEach(() => {
  cleanup();
  vi.unstubAllGlobals();
});

const stores = [{ id: "1", name: "Oakland", address: "1 Main St, Oakland, CA 94607", timezone: "America/Los_Angeles" }];
const lookup = {
  voucherNo: "VC1",
  orderNo: "S1",
  title: "4-Wash Pass",
  buyerMasked: "Customer #1234",
  totalUses: 4,
  usedUses: 1,
  remainingUses: 3,
  maxUsesPerRedemption: 2,
  validTo: "2026-12-01T07:59:59Z",
  storeEligible: true,
  redeemable: true,
};

describe("核销台（迭代 5 切片 5A）", () => {
  it("扫码查券后确认核销，带门店与新的 requestId", async () => {
    serve(
      { path: "/api/admin/v1/fulfillment/vouchers/stores", body: stores },
      { path: "/api/admin/v1/fulfillment/vouchers/redemptions", body: { items: [], total: 0, page: 1, size: 20 } },
      { method: "POST", path: "/api/admin/v1/fulfillment/vouchers/lookup", body: lookup },
      {
        method: "POST",
        path: "/api/admin/v1/fulfillment/vouchers/redeem",
        body: { redemptionNo: "RD1", voucherNo: "VC1", storeId: "1", uses: 2, redeemedAt: "2026-11-03T00:00:00Z" },
      },
    );
    renderPage(<VoucherDeskPage />);
    await waitFor(() => expect(screen.getByText("Oakland（1 Main St, Oakland, CA 94607）")).toBeTruthy());
    fireEvent.change(screen.getByLabelText("动态核销码"), { target: { value: "tok.sig" } });
    fireEvent.click(screen.getByRole("button", { name: /查\s?券/ }));
    expect(await screen.findByText("4-Wash Pass")).toBeTruthy();
    expect(calls.find((c) => c.path.endsWith("/lookup"))?.body).toEqual({ storeId: "1", redeemToken: "tok.sig" });
    fireEvent.change(screen.getByLabelText("核销次数"), { target: { value: "2" } });
    fireEvent.click(screen.getByRole("button", { name: /确认核销/ }));
    await waitFor(() => expect(calls.some((c) => c.path.endsWith("/redeem"))).toBe(true));
    const body = calls.find((c) => c.path.endsWith("/redeem"))?.body as Record<string, unknown>;
    expect(body).toMatchObject({ voucherNo: "VC1", storeId: "1", uses: 2 });
    expect(String(body.requestId)).toMatch(/^rd-/);
  });

  it("不可核销给出原因；核销记录可撤销", async () => {
    serve(
      { path: "/api/admin/v1/fulfillment/vouchers/stores", body: stores },
      {
        path: "/api/admin/v1/fulfillment/vouchers/redemptions",
        body: {
          items: [{ redemptionNo: "RD9", voucherNo: "VC1", title: "4-Wash Pass", storeName: "Oakland", uses: 1, reversible: true }],
          total: 1,
          page: 1,
          size: 20,
        },
      },
      { method: "POST", path: "/api/admin/v1/fulfillment/vouchers/lookup", body: { ...lookup, redeemable: false, reason: "storeNotEligible", storeEligible: false } },
      { method: "POST", path: "/api/admin/v1/fulfillment/vouchers/redemptions/RD9/reverse", status: 204 },
    );
    renderPage(<VoucherDeskPage />);
    fireEvent.click(await screen.findByRole("tab", { name: "备用码" }));
    fireEvent.change(screen.getByLabelText("8 位备用码"), { target: { value: "12345678" } });
    fireEvent.change(screen.getByLabelText("手机后 4 位"), { target: { value: "0100" } });
    fireEvent.click(screen.getAllByRole("button", { name: /查\s?券/ }).at(-1)!);
    expect(await screen.findByText("不可核销：本门店不适用")).toBeTruthy();
    fireEvent.click(await screen.findByRole("button", { name: /撤\s?销/ }));
    await waitFor(() => expect(calls.some((c) => c.path.endsWith("/RD9/reverse"))).toBe(true));
  });
});

describe("凭证池与门店（迭代 5 切片 5A）", () => {
  it("概况、导入与异常重试", async () => {
    serve(
      {
        path: "/api/admin/v1/fulfillment/credentials/failures",
        body: [{ fulfillmentNo: "FO1", orderNo: "S9", type: "CREDENTIAL", lastError: "FUL_CREDENTIAL_POOL_EMPTY", retryCount: 12 }],
      },
      { method: "POST", path: "/api/admin/v1/fulfillment/credentials/imports", body: { batchNo: "B1", imported: 2, duplicates: 1, rejected: 0, availableAfter: 2 } },
      { method: "POST", path: "/api/admin/v1/fulfillment/credentials/failures/S9/retry", status: 204 },
      {
        path: "/api/admin/v1/fulfillment/credentials",
        body: [{ offerId: "77", title: "Game Key", sellerSku: "GK", available: 0, allocated: 3, voided: 1, low: true }],
      },
    );
    renderPage(<CredentialPoolPage />);
    expect(await screen.findByText("Game Key")).toBeTruthy();
    expect(screen.getByText("已转人工")).toBeTruthy();
    // 发放异常的类型与原因码走字典（变更 iteration-5 #758）
    expect(screen.getByText("数字凭证")).toBeTruthy();
    expect(screen.getByText("凭证池已空，请补货（FUL_CREDENTIAL_POOL_EMPTY）")).toBeTruthy();
    expect(screen.queryByText("CREDENTIAL")).toBeNull();
    fireEvent.click(screen.getByRole("button", { name: /补\s?货/ }));
    const dialog = await lastDialog();
    fireEvent.change(within(dialog).getByLabelText("批次号"), { target: { value: "B1" } });
    fireEvent.change(within(dialog).getByLabelText("凭证"), { target: { value: "A\nB\nA" } });
    fireEvent.click(within(dialog).getByRole("button", { name: /导\s?入/ }));
    await waitFor(() => expect(calls.some((c) => c.path.endsWith("/imports"))).toBe(true));
    expect(calls.find((c) => c.path.endsWith("/imports"))?.body).toEqual({ offerId: "77", batchNo: "B1", codes: "A\nB\nA" });
    fireEvent.click(screen.getByRole("button", { name: /立即重试/ }));
    await waitFor(() => expect(calls.some((c) => c.path.endsWith("/S9/retry"))).toBe(true));
  });

  it("门店新建", async () => {
    serve(
      { method: "POST", path: "/api/admin/v1/merchant/stores", body: { id: "2", name: "SF", status: "ACTIVE", version: 0 } },
      { path: "/api/admin/v1/merchant/stores", body: [{ id: "1", name: "Oakland", address: "1 Main St", city: "Oakland", state: "CA", zip: "94607", timezone: "America/Los_Angeles", status: "ACTIVE", version: 0 }] },
    );
    renderPage(<StoresPage />);
    expect(await screen.findByText("Oakland")).toBeTruthy();
    fireEvent.click(screen.getByRole("button", { name: /新建门店/ }));
    const dialog = await lastDialog();
    fireEvent.change(within(dialog).getByLabelText("名称"), { target: { value: "SF" } });
    fireEvent.change(within(dialog).getByLabelText("街道地址"), { target: { value: "2 Market St" } });
    fireEvent.change(within(dialog).getByLabelText("城市"), { target: { value: "San Francisco" } });
    fireEvent.change(within(dialog).getByLabelText("州"), { target: { value: "CA" } });
    fireEvent.change(within(dialog).getByLabelText("邮编"), { target: { value: "94105" } });
    fireEvent.click(within(dialog).getByRole("button", { name: /OK|确定|确 定/ }));
    await waitFor(() => expect(calls.some((c) => c.method === "POST" && c.path.endsWith("/merchant/stores"))).toBe(true));
    expect(calls.find((c) => c.method === "POST")?.body).toMatchObject({ name: "SF", state: "CA", status: "ACTIVE" });
  });
});

describe("商品履约配置表单（迭代 5 切片 5A）", () => {
  it("雪花门店号不丢精度（功能验证 #391：转 Number 后核销台显示“本门店不适用”）", () => {
    const cfg = toFulfillmentConfig("VOUCHER", { vcTotalUses: 2, vcValidDays: 30, vcStoreIds: ["2117850444646391810"] });
    expect(cfg?.storeIds).toEqual(["2117850444646391810"]);
  });

  it("服务券与凭证配置的表单值往返", () => {
    const v = { vcTotalUses: 4, vcValidityMode: "DAYS" as const, vcValidDays: 30, vcAllStores: false, vcStoreIds: ["1", "2"], vcMaxPer: 2, vcRefundPolicy: "ANYTIME" };
    const cfg = toFulfillmentConfig("VOUCHER", v);
    expect(cfg).toEqual({ totalUses: 4, maxUsesPerRedemption: 2, refundPolicy: "ANYTIME", validDays: 30, storeIds: ["1", "2"] });
    expect(fromFulfillmentConfig(cfg)).toMatchObject({ vcTotalUses: 4, vcValidDays: 30, vcStoreIds: ["1", "2"], vcAllStores: false });
    expect(toFulfillmentConfig("VOUCHER", { ...v, vcValidityMode: "DATE", vcValidTo: "2027-01-31", vcAllStores: true })).toMatchObject({
      validTo: "2027-01-31",
      allStores: true,
    });
    expect(toFulfillmentConfig("CREDENTIAL", {})).toEqual({ source: "POOL", delivery: "LINK", lowStockThreshold: 10, autoCompleteDays: 3 });
    expect(toFulfillmentConfig("PHYSICAL", v)).toBeUndefined();
  });
});
