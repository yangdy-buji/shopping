import { cleanup, fireEvent, screen, waitFor, within } from "@testing-library/react";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { calls, lastDialog, pick, renderPage, serve, type Route_ } from "../../test-utils";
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
  payMethods: ["TRANSFER", "RECORD"],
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

  const ok = (dialog: HTMLElement) => fireEvent.click(within(dialog).getByRole("button", { name: /OK|确\s*定/ }));
  const fill = (dialog: HTMLElement, label: string, value: string) => fireEvent.change(within(dialog).getByLabelText(label), { target: { value } });
  const writer = session(["settlement:read", "settlement:seller"]);

  it("立即出账要先确认；明细可按状态筛选", async () => {
    serve(
      writer,
      { path: `${base}/balances`, body: [{ sellerId: "9", sellerName: "Acme", due: usd("72.00") }, { sellerId: "8", due: usd("0.00") }] },
      { method: "POST", path: `${base}/9/bills`, body: bill({}) },
      {
        path: `${base}/9/entries`,
        body: {
          items: [
            { entryNo: "E1", entryType: "SALE", orderNo: "S1", commission: usd("8.00"), commissionRate: 0.1, status: "DUE", settleAt: "2026-12-01T00:00:00Z" },
            { entryNo: "E2", entryType: "FEE", commission: usd("0.00"), status: "PENDING" },
          ],
          total: 2,
        },
      },
    );
    renderPage(<SellerSettlementPage />);
    const buttons = await screen.findAllByRole("button", { name: "立即出账" });
    expect((buttons[1] as HTMLButtonElement).disabled).toBe(true);
    fireEvent.click(buttons[0]);
    expect(posts()).toHaveLength(0);
    ok(await screen.findByRole("tooltip"));
    await waitFor(() => expect(posts()[0]?.path).toBe(`${base}/9/bills`));

    fireEvent.click(screen.getAllByRole("button", { name: /^明\s*细$/ })[0]);
    expect(await screen.findByText("8.00 USD（10%）")).toBeTruthy();
    expect(screen.getByText("等待签收")).toBeTruthy();
    await pick("状态", "可结算");
    await waitFor(() => expect(calls.some((c) => c.path.includes("/9/entries") && c.path.includes("status=DUE"))).toBe(true));
  });

  it("转账先确认；被拒时说明原因，结算单可再转", async () => {
    serve(
      writer,
      { path: `${base}/bills?`, body: { items: [bill({ payoutError: "INSUFFICIENT_BALANCE" }), bill({ billNo: "SB4", status: "PAYING" })], total: 2 } },
      { method: "POST", path: `${base}/bills/SB1/transfer`, body: bill({ payoutError: "INSUFFICIENT_BALANCE" }) },
    );
    renderPage(<SellerSettlementPage />, "/?tab=bills");
    expect(await screen.findByText("上次转账被拒：余额不足")).toBeTruthy();
    const paying = screen.getByText("SB4").closest("tr") as HTMLElement;
    expect(within(paying).getByText("转账中")).toBeTruthy();
    expect(within(paying).queryByRole("button", { name: /^转\s*账$/ })).toBeNull();
    fireEvent.click(await screen.findByRole("button", { name: /^转\s*账$/ }));
    expect(posts()).toHaveLength(0);
    ok(await screen.findByRole("tooltip"));
    await waitFor(() => expect(posts()[0]?.path).toBe(`${base}/bills/SB1/transfer`));
    await waitFor(() => expect(screen.getAllByText("上次转账被拒：余额不足").length).toBeGreaterThan(1));
  });

  it("只给这家商家能用的付款方式；渠道处理中不算被拒", async () => {
    serve(
      writer,
      { path: `${base}/bills?`, body: { items: [bill({ payMethods: ["TRANSFER"] }), bill({ billNo: "SB5", payMethods: ["RECORD"] })], total: 2 } },
      { method: "POST", path: `${base}/bills/SB1/transfer`, body: bill({ status: "PAYING", payoutError: "PROCESSING" }) },
    );
    renderPage(<SellerSettlementPage />, "/?tab=bills");
    const online = (await screen.findByText("SB1")).closest("tr") as HTMLElement;
    const offline = screen.getByText("SB5").closest("tr") as HTMLElement;
    expect(await within(offline).findByText("登记付款")).toBeTruthy();
    expect(within(offline).queryByRole("button", { name: /^转\s*账$/ })).toBeNull();
    expect(within(online).queryByText("登记付款")).toBeNull();
    fireEvent.click(within(online).getByRole("button", { name: /^转\s*账$/ }));
    ok(await screen.findByRole("tooltip"));
    expect(await screen.findByText("已提交转账")).toBeTruthy();
  });

  const acme = { path: `${base}/balances`, body: [{ sellerId: "9", sellerName: "Acme", due: usd("0.00") }] };
  const transferRow = { transferNo: "PT1", billNo: "SB1", kind: "TRANSFER", amount: usd("72.00"), status: "DONE", channelId: "tr_1", createdAt: "2026-12-01T00:00:00Z" };

  it("撤回货款：被拒后换新请求号重试", async () => {
    serve(
      writer,
      acme,
      { path: `${base}/9/payout`, body: { available: true, status: "ACTIVE", channelAccountId: "acct_1", requirements: [], transfers: [transferRow, { ...transferRow, transferNo: "PT2", kind: "REVERSAL", status: "PENDING" }] } },
      { method: "POST", path: `${base}/bills/SB1/recover`, body: { ...transferRow, kind: "REVERSAL", status: "FAILED", failCode: "INSUFFICIENT_BALANCE" } },
    );
    renderPage(<SellerSettlementPage />);
    fireEvent.click(await screen.findByRole("button", { name: "收款账户" }));
    expect(await screen.findByText("acct_1")).toBeTruthy();
    expect(screen.getByText("可以收款")).toBeTruthy();
    const recover = await screen.findAllByRole("button", { name: "撤回货款" });
    expect(recover).toHaveLength(1);
    fireEvent.click(recover[0]);
    const dialog = await lastDialog();
    fill(dialog, "金额", "20");
    fill(dialog, "理由", " 拒付 ");
    ok(dialog);
    await waitFor(() => expect(posts()).toHaveLength(1));
    expect(posts()[0].body).toMatchObject({ amount: "20", reason: "拒付" });
    expect(await screen.findByText("渠道拒绝了撤回：余额不足")).toBeTruthy();
    ok(dialog);
    await waitFor(() => expect(posts()).toHaveLength(2));
    expect((posts()[1].body as { requestNo: string }).requestNo).not.toBe((posts()[0].body as { requestNo: string }).requestNo);
  });

  it("本站点不能在线转账时说明改用线下付款", async () => {
    serve(writer, acme, { path: `${base}/9/payout`, body: { available: false, status: "NONE", transfers: [] } });
    renderPage(<SellerSettlementPage />);
    fireEvent.click(await screen.findByRole("button", { name: "收款账户" }));
    expect(await screen.findByText("本站点不能在线转账，请线下付款后登记。")).toBeTruthy();
    expect(screen.queryByText("没有开通")).toBeNull();
  });

  it("作废结算单必须写理由；作废失败时弹窗不关", async () => {
    serve(
      writer,
      { path: `${base}/bills?`, body: { items: [bill({}), bill({ billNo: "SB3", status: "VOID", closeReason: "金额不对" })], total: 2 } },
      { path: `${base}/9/entries`, body: { items: [], total: 0 } },
      { method: "POST", path: `${base}/bills/SB1/void`, status: 409, body: { code: "X", message: "结算单已付款" } },
    );
    renderPage(<SellerSettlementPage />, "/?tab=bills");
    expect(await screen.findByText("金额不对")).toBeTruthy();
    fireEvent.click(await screen.findByRole("button", { name: /作\s*废/ }));
    const dialog = await lastDialog();
    expect((within(dialog).getByRole("button", { name: /OK|确\s*定/ }) as HTMLButtonElement).disabled).toBe(true);
    fill(dialog, "理由", " 金额不对 ");
    ok(dialog);
    await waitFor(() => expect(posts()[0]?.body).toEqual({ reason: "金额不对" }));
    expect(await screen.findByText("结算单已付款")).toBeTruthy();
    expect(within(dialog).getByLabelText("理由")).toBeTruthy();

    fireEvent.click(screen.getByRole("button", { name: "SB1" }));
    await waitFor(() => expect(calls.some((c) => c.path.includes("/9/entries") && c.path.includes("billNo=SB1"))).toBe(true));
    await pick("结算单状态", "已付款");
    await waitFor(() => expect(calls.some((c) => c.path.includes("/bills?") && c.path.includes("status=PAID"))).toBe(true));
  });

  it("解除暂停带类型、单号与理由", async () => {
    serve(
      writer,
      { path: `${base}/holds`, body: [{ holdType: "DISPUTE", refNo: "D1", sellerId: "9", orderNo: "S1", amount: usd("36.00"), heldAt: "2026-12-01T00:00:00Z" }] },
      { method: "POST", path: `${base}/holds/DISPUTE/D1/release`, status: 204 },
    );
    renderPage(<SellerSettlementPage />, "/?tab=holds");
    fireEvent.click(await screen.findByRole("button", { name: "解除暂停" }));
    const dialog = await lastDialog();
    fill(dialog, "理由", "平台承担");
    ok(dialog);
    await waitFor(() => expect(posts()[0]).toMatchObject({ path: `${base}/holds/DISPUTE/D1/release`, body: { reason: "平台承担" } }));
  });

  it("败诉的拒付可以由商家承担，没败诉的不行", async () => {
    const hold = { holdType: "DISPUTE", sellerId: "9", amount: usd("36.00"), heldAt: "2026-12-01T00:00:00Z" };
    serve(
      writer,
      { path: `${base}/holds`, body: [{ ...hold, refNo: "D1", orderNo: "S1" }, { ...hold, refNo: "D2", orderNo: "S2", lost: usd("36.00") }] },
      { method: "POST", path: `${base}/holds/DISPUTE/D2/charge`, body: [] },
    );
    renderPage(<SellerSettlementPage />, "/?tab=holds");
    expect(await screen.findByText("拒付（已败诉）")).toBeTruthy();
    fireEvent.click(screen.getByRole("button", { name: "由商家承担" }));
    const dialog = await lastDialog();
    fill(dialog, "理由", "商家没发货");
    ok(dialog);
    await waitFor(() => expect(posts()[0]).toMatchObject({ path: `${base}/holds/DISPUTE/D2/charge`, body: { reason: "商家没发货" } }));
  });

  it("向商家收取的调账按负数提交", async () => {
    serve(writer, { path: `${base}/adjustments`, body: { items: [], total: 0 } }, { method: "POST", path: `${base}/9/adjustments`, body: {} });
    renderPage(<SellerSettlementPage />, "/?tab=adjustments");
    fireEvent.click(await screen.findByRole("button", { name: "发起调账" }));
    const dialog = await lastDialog();
    fill(dialog, "商家编号", "9");
    await pick("方向", "向商家收取");
    fill(dialog, "金额", "15");
    fill(dialog, "理由", "少收运费");
    ok(dialog);
    await waitFor(() => expect(posts()[0]?.body).toEqual({ amount: "-15", reason: "少收运费" }));
  });

  it("停用商家扣点；平台默认没有停用，已失效的要打开开关才显示", async () => {
    const rule = { rate: 0.1, includeFreight: true, effectiveFrom: "2026-12-01T00:00:00Z" };
    serve(
      writer,
      {
        path: `${base}/commission-rules`,
        body: [
          { ...rule, id: "1", scopeType: "PLATFORM", scopeId: "0", state: "CURRENT" },
          { ...rule, id: "2", scopeType: "SELLER", scopeId: "9", state: "CURRENT" },
          { ...rule, id: "3", scopeType: "OFFER", scopeId: "77", state: "ENDED", includeFreight: false },
        ],
      },
      { method: "POST", path: `${base}/commission-rules/2/retire`, status: 204 },
    );
    renderPage(<SellerSettlementPage />, "/?tab=rules");
    expect(await screen.findByText("商家 9")).toBeTruthy();
    expect(screen.queryByText("商品 77")).toBeNull();
    const retire = await screen.findAllByRole("button", { name: /停\s*用/ });
    expect(retire).toHaveLength(1);
    fireEvent.click(retire[0]);
    const dialog = await lastDialog();
    fill(dialog, "理由", "合同到期");
    ok(dialog);
    await waitFor(() => expect(posts()[0]?.path).toBe(`${base}/commission-rules/2/retire`));
    fireEvent.click(screen.getByLabelText("显示已失效"));
    expect(await screen.findByText("商品 77")).toBeTruthy();
  });
});
