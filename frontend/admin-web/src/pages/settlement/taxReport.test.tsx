import { cleanup, fireEvent, screen, waitFor } from "@testing-library/react";
import dayjs from "dayjs";
import quarterOfYear from "dayjs/plugin/quarterOfYear";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { calls, renderPage, serve } from "../../test-utils";
import { SellerSettlementPage } from "./SellerSettlementPage";

dayjs.extend(quarterOfYear);
const base = "/api/admin/v1/settlement/sellers";
const session = (siteCountry: string, permissions = ["settlement:read", "settlement:seller", "merchant:review"]) => ({ path: "/api/admin/v1/session", body: { staffId: "5", permissions, siteCountry } });
const balances = { path: `${base}/balances`, body: [] };

describe("商家报送数据（#1073）", () => {
  beforeEach(() => {
    calls.length = 0;
    vi.stubGlobal("URL", Object.assign(URL, { createObjectURL: vi.fn(() => "blob:x"), revokeObjectURL: vi.fn() }));
  });
  afterEach(() => {
    cleanup();
    vi.unstubAllGlobals();
  });

  it("导出身份信息，收入信息缺省导出上一个季度", async () => {
    serve(session("CN"), balances, { method: "POST", path: `${base}/tax-report/`, body: {} });
    renderPage(<SellerSettlementPage />, "/?tab=tax-report");
    fireEvent.click(await screen.findByRole("button", { name: "导出身份信息" }));
    await waitFor(() => expect(calls.some((c) => c.path === `${base}/tax-report/identities`)).toBe(true));
    fireEvent.click(screen.getByRole("button", { name: "导出收入信息" }));
    const last = dayjs().subtract(1, "quarter");
    await waitFor(() => expect(calls.find((c) => c.path === `${base}/tax-report/incomes`)?.body).toEqual({ year: last.year(), quarter: last.quarter() }));
  });

  it("美国站没有这个页签；没有商家审核权限也看不到", async () => {
    serve(session("US"), balances);
    const { unmount } = renderPage(<SellerSettlementPage />);
    await screen.findByRole("tab", { name: "扣点规则" });
    expect(screen.queryByRole("tab", { name: "报送数据" })).toBeNull();
    unmount();
    serve(session("CN", ["settlement:read", "settlement:seller"]), balances);
    renderPage(<SellerSettlementPage />);
    await screen.findByRole("tab", { name: "扣点规则" });
    expect(screen.queryByRole("tab", { name: "报送数据" })).toBeNull();
  });
});
