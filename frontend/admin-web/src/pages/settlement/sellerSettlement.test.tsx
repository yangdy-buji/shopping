import { cleanup, fireEvent, screen, waitFor, within } from "@testing-library/react";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { calls, lastDialog, renderPage, serve, type Route_ } from "../../test-utils";
import { SellerSettlementPage } from "./SellerSettlementPage";

const usd = (amount: string) => ({ amount, currency: "USD" });
const base = "/api/admin/v1/settlement/sellers";
const session = (permissions: string[]): Route_ => ({ path: "/api/admin/v1/session", body: { staffId: "5", permissions } });
const bill = (over: object) => ({
  billNo: "SB1",
  sellerId: "9",
  sellerName: "Acme",
  periodStart: "2026-11-01",
  periodEnd: "2026-11-30",
  netAmount: usd("72.00"),
  status: "CREATED",
  heldOrders: 0,
  ...over,
});
const posts = () => calls.filter((c) => c.method === "POST");

describe("商家结算", () => {
  beforeEach(() => {
    calls.length = 0;
  });
  afterEach(() => {
    cleanup();
    vi.unstubAllGlobals();
  });

  it("只有查看权限时看得到余额，没有出账按钮", async () => {
    serve(session(["settlement:read"]), {
      path: `${base}/balances`,
      body: [{ sellerId: "9", sellerName: "Acme", pending: usd("36.00"), held: usd("0.00"), due: usd("72.00"), billed: usd("0.00"), settled: usd("0.00") }],
    });
    renderPage(<SellerSettlementPage />);
    expect(await screen.findByText("72.00 USD")).toBeTruthy();
    expect(screen.getByText(/^明\s*细$/)).toBeTruthy();
    expect(screen.queryByText("立即出账")).toBeNull();
  });

  it("登记付款带日期与凭证号；有暂停订单的结算单不能付款", async () => {
    serve(
      session(["settlement:read", "settlement:seller"]),
      { path: `${base}/bills?`, body: { items: [bill({}), bill({ billNo: "SB2", heldOrders: 1 })], total: 2 } },
      { method: "POST", path: `${base}/bills/SB1/pay`, body: bill({ status: "PAID" }) },
    );
    renderPage(<SellerSettlementPage />, "/?tab=bills");
    const held = (await screen.findByText("SB2")).closest("tr") as HTMLElement;
    expect(within(held).getByText("登记付款").closest("button")?.disabled).toBe(true);

    const row = screen.getByText("SB1").closest("tr") as HTMLElement;
    fireEvent.click(await within(row).findByText("登记付款"));
    const dialog = await lastDialog();
    fireEvent.change(within(dialog).getByLabelText("付款凭证号"), { target: { value: " BANK-1 " } });
    fireEvent.click(within(dialog).getByRole("button", { name: /OK|确\s*定/ }));
    await waitFor(() => expect(posts()).toHaveLength(1));
    expect(posts()[0].path).toBe(`${base}/bills/SB1/pay`);
    expect(posts()[0].body).toMatchObject({ reference: "BANK-1", paidOn: expect.stringMatching(/^\d{4}-\d\d-\d\d$/) });
  });

  it("自己发起的调账不能自己复核", async () => {
    const row = { sellerId: "9", sellerName: "Acme", amount: usd("-15.00"), status: "PENDING_APPROVAL" };
    serve(
      session(["settlement:read", "settlement:seller"]),
      { path: `${base}/adjustments`, body: { items: [{ ...row, adjustmentNo: "SA1", createdBy: "5" }, { ...row, adjustmentNo: "SA2", createdBy: "6" }], total: 2 } },
      { method: "POST", path: `${base}/adjustments/SA2/review`, body: {} },
    );
    renderPage(<SellerSettlementPage />, "/?tab=adjustments");
    const own = (await screen.findByText("SA1")).closest("tr") as HTMLElement;
    expect(await within(own).findByText("须由另一人复核")).toBeTruthy();
    const other = screen.getByText("SA2").closest("tr") as HTMLElement;
    fireEvent.click(within(other).getByRole("button", { name: /通\s*过/ }));
    const dialog = await lastDialog();
    expect(posts()).toHaveLength(0);
    fireEvent.click(within(dialog).getByRole("button", { name: /OK|确\s*定/ }));
    await waitFor(() => expect(posts()[0]?.body).toEqual({ approved: true }));
  });

  it("扣点按百分比填写、按小数提交", async () => {
    serve(session(["settlement:read", "settlement:seller"]), { path: `${base}/commission-rules`, body: [] }, { method: "POST", path: `${base}/commission-rules`, body: {} });
    renderPage(<SellerSettlementPage />, "/?tab=rules");
    fireEvent.click(await screen.findByRole("button", { name: "设置扣点" }));
    const dialog = await lastDialog();
    fireEvent.change(within(dialog).getByLabelText("扣点（%）"), { target: { value: "8.5" } });
    fireEvent.click(within(dialog).getByRole("button", { name: /OK|确\s*定/ }));
    await waitFor(() => expect(posts()[0]?.body).toMatchObject({ scopeType: "PLATFORM", scopeId: "0", rate: 0.085, includeFreight: true }));
  });
});
