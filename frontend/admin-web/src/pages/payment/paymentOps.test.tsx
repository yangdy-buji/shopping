import { cleanup, fireEvent, screen, waitFor, within } from "@testing-library/react";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { calls, lastDialog, pick, renderPage, serve } from "../../test-utils";
import { failCodeText, refundReasonText } from "./paymentOpsApi";
import { PaymentOpsPage } from "./PaymentOpsPage";
import { ReconcilePage, utcYesterday } from "./ReconcilePage";

const refund = (over: Record<string, unknown> = {}) => ({
  refundNo: "RF1",
  payNo: "PAY1",
  txnNo: "TXN1",
  bizType: "AFTERSALE",
  bizNo: "AS1",
  amount: { amount: "12.50", currency: "USD" },
  provider: "stripe",
  method: "ONLINE",
  status: "FAILED",
  failCode: "expired_or_canceled_card",
  attemptCount: 1,
  createdAt: "2026-11-02T00:00:00Z",
  ...over,
});

const detail = (over: Record<string, unknown> = {}) => ({
  refund: refund(),
  parentOrderNo: "PO1",
  reason: "return",
  attempts: [
    { attemptNo: "RA1", seq: 1, status: "FAILED", failCode: "expired_or_canceled_card", permanentFailure: true, retryCount: 0 },
  ],
  allowedActions: ["RETRY", "OFFLINE_REQUEST"],
  ...over,
});

const session = (perms: string[]) => ({ path: "/api/admin/v1/session", body: { staffId: "6", permissions: perms } });

describe("支付与退款", () => {
  beforeEach(() => {
    calls.length = 0;
  });
  afterEach(() => {
    cleanup();
    vi.unstubAllGlobals();
  });

  it("失败码与退款原因的字典：已登记的显示说明，未登记的原样显示", () => {
    expect(failCodeText("lost_or_stolen_card")).toBe("卡已挂失（lost_or_stolen_card）");
    expect(failCodeText("brand_new_code")).toBe("brand_new_code");
    expect(failCodeText(undefined)).toBe("—");
    expect(refundReasonText("DEFECTIVE", { DEFECTIVE: "质量问题" })).toBe("质量问题");
    expect(refundReasonText("DUPLICATE_PAYMENT", {})).toBe("重复支付退款");
    expect(refundReasonText("free text", {})).toBe("free text");
    expect(refundReasonText(null, {})).toBe("—");
  });

  it("退款失败邮件的链接（UAT E24）：按 URL 的状态与退款单号筛选", async () => {
    serve(
      session(["payment:read"]),
      { path: "/api/admin/v1/payment/ops-counts", body: { failedRefunds: 1, offlinePending: 0 } },
      { path: "/api/admin/v1/payment/refunds", body: { items: [refund()], total: 1, page: 1, size: 20 } },
    );
    renderPage(<PaymentOpsPage />, "/payment/ops?status=FAILED&keyword=RF1");
    expect(await screen.findByRole("button", { name: "RF1" })).toBeTruthy();
    const listCall = calls.find((c) => c.path.startsWith("/api/admin/v1/payment/refunds?"))!;
    const q = new URLSearchParams(listCall.path.split("?")[1]);
    expect(q.get("status")).toBe("FAILED");
    expect(q.get("keyword")).toBe("RF1");
    expect((screen.getByLabelText("退款关键字") as HTMLInputElement).value).toBe("RF1");
  });

  it("URL 里未知的状态忽略", async () => {
    serve(
      session(["payment:read"]),
      { path: "/api/admin/v1/payment/ops-counts", body: { failedRefunds: 0, offlinePending: 0 } },
      { path: "/api/admin/v1/payment/refunds", body: { items: [], total: 0, page: 1, size: 20 } },
    );
    renderPage(<PaymentOpsPage />, "/payment/ops?status=BOGUS");
    await waitFor(() => expect(calls.some((c) => c.path.startsWith("/api/admin/v1/payment/refunds?"))).toBe(true));
    const listCall = calls.find((c) => c.path.startsWith("/api/admin/v1/payment/refunds?"))!;
    expect(new URLSearchParams(listCall.path.split("?")[1]).get("status")).toBeNull();
  });

  it("列出退款单，打开详情看渠道尝试并登记线下退款", async () => {
    serve(
      session(["payment:read", "payment:refund:manage"]),
      { path: "/api/admin/v1/payment/ops-counts", body: { failedRefunds: 1, offlinePending: 0 } },
      { method: "POST", path: "/api/admin/v1/payment/refunds/RF1/offline", body: detail({ allowedActions: ["OFFLINE_REVIEW"] }) },
      { path: "/api/admin/v1/payment/refunds/RF1", body: detail() },
      { path: "/api/admin/v1/payment/refunds", body: { items: [refund()], total: 1, page: 1, size: 20 } },
    );
    renderPage(<PaymentOpsPage />);
    fireEvent.click(await screen.findByRole("button", { name: "RF1" }));
    // 业务类型与失败码走字典（UAT §6.2 第 9 条）
    // 列表“业务”列为类型 Tag + 单号（一行），详情仍为“类型 单号”
    expect(screen.getAllByText("售后退款").some((e) => e.classList.contains("ant-tag"))).toBe(true);
    expect(screen.getAllByText("AS1").length).toBeGreaterThan(0);
    expect(screen.getAllByText("卡已过期或注销（expired_or_canceled_card）").length).toBeGreaterThan(0);
    const drawer = await lastDialog();
    expect(await within(drawer).findByText("RA1")).toBeTruthy();
    expect(within(drawer).getByText("失败")).toBeTruthy();
    expect(within(drawer).getByRole("button", { name: "重试退款" })).toBeTruthy();
    fireEvent.click(within(drawer).getByRole("button", { name: "登记线下退款" }));
    const modal = await lastDialog();
    await pick("线下方式", "支票", modal);
    fireEvent.change(within(modal).getByLabelText("支票号 / 转账流水号"), { target: { value: " 100234 " } });
    fireEvent.click(within(modal).getByRole("button", { name: /登\s*记/ }));
    await waitFor(() =>
      expect(calls.find((c) => c.method === "POST" && c.path.endsWith("/refunds/RF1/offline"))?.body).toEqual({
        channel: "CHECK",
        offlineRef: "100234",
      }),
    );
  });

  it("没有管理权限时只读：不显示重试与登记按钮", async () => {
    serve(
      session(["payment:read"]),
      { path: "/api/admin/v1/payment/ops-counts", body: { failedRefunds: 0, offlinePending: 0 } },
      { path: "/api/admin/v1/payment/refunds/RF1", body: detail() },
      { path: "/api/admin/v1/payment/refunds", body: { items: [refund()], total: 1, page: 1, size: 20 } },
    );
    renderPage(<PaymentOpsPage />);
    fireEvent.click(await screen.findByRole("button", { name: "RF1" }));
    const drawer = await lastDialog();
    expect(await within(drawer).findByText("RA1")).toBeTruthy();
    expect(within(drawer).queryByRole("button", { name: "重试退款" })).toBeNull();
  });

  it("待复核的线下退款可复核通过", async () => {
    serve(
      session(["*"]),
      { path: "/api/admin/v1/payment/ops-counts", body: { failedRefunds: 0, offlinePending: 1 } },
      {
        method: "POST",
        path: "/api/admin/v1/payment/refunds/RF1/offline/review",
        body: detail({ refund: refund({ status: "OFFLINE_DONE" }), allowedActions: [] }),
      },
      {
        path: "/api/admin/v1/payment/refunds/RF1",
        body: detail({
          refund: refund({ status: "OFFLINE_PENDING", method: "OFFLINE" }),
          offline: { channel: "CHECK", offlineRef: "100234", requestedBy: "5" },
          allowedActions: ["OFFLINE_REVIEW"],
        }),
      },
      { path: "/api/admin/v1/payment/refunds", body: { items: [refund({ status: "OFFLINE_PENDING" })], total: 1, page: 1, size: 20 } },
    );
    renderPage(<PaymentOpsPage />);
    fireEvent.click(await screen.findByRole("button", { name: "RF1" }));
    const drawer = await lastDialog();
    expect(await within(drawer).findByText("100234")).toBeTruthy();
    fireEvent.click(within(drawer).getByRole("button", { name: "复核通过" }));
    // 先确认：确认前不发请求（外部 review 2026-12-19）
    const confirm = await lastDialog();
    expect(within(confirm).getByText(/记为线下已退款/)).toBeTruthy();
    expect(calls.some((c) => c.method === "POST")).toBe(false);
    fireEvent.click(within(confirm).getByRole("button", { name: "确认通过" }));
    await waitFor(() =>
      expect(calls.find((c) => c.method === "POST" && c.path.endsWith("/offline/review"))?.body).toEqual({ approved: true }),
    );
  });

  it("线下退款驳回先确认并写明后果：确认前不发请求，确认后发", async () => {
    serve(
      session(["*"]),
      { path: "/api/admin/v1/payment/ops-counts", body: { failedRefunds: 0, offlinePending: 1 } },
      { method: "POST", path: "/api/admin/v1/payment/refunds/RF1/offline/review", body: detail() },
      {
        path: "/api/admin/v1/payment/refunds/RF1",
        body: detail({
          refund: refund({ status: "OFFLINE_PENDING", method: "OFFLINE" }),
          offline: { channel: "CHECK", offlineRef: "100234", requestedBy: "5" },
          allowedActions: ["OFFLINE_REVIEW"],
        }),
      },
      { path: "/api/admin/v1/payment/refunds", body: { items: [refund({ status: "OFFLINE_PENDING" })], total: 1, page: 1, size: 20 } },
    );
    renderPage(<PaymentOpsPage />);
    fireEvent.click(await screen.findByRole("button", { name: "RF1" }));
    const drawer = await lastDialog();
    fireEvent.click(await within(drawer).findByRole("button", { name: /驳\s*回/ }));
    const confirm = await lastDialog();
    expect(within(confirm).getByText(/释放预留的可退金额，退款单回到“失败”状态/)).toBeTruthy();
    expect(calls.some((c) => c.method === "POST")).toBe(false);
    fireEvent.click(within(confirm).getByRole("button", { name: "确认驳回" }));
    await waitFor(() =>
      expect(calls.find((c) => c.method === "POST" && c.path.endsWith("/offline/review"))?.body).toEqual({ approved: false }),
    );
  });

  it("支付单页签按关键字搜索并查看尝试与流水", async () => {
    serve(
      session(["payment:read"]),
      { path: "/api/admin/v1/payment/ops-counts", body: { failedRefunds: 0, offlinePending: 0 } },
      {
        path: "/api/admin/v1/payment/orders/PAY1",
        body: {
          order: { payNo: "PAY1" },
          transactions: [
            { txnNo: "TXN1", status: "SUCCEEDED", cardBrand: "visa", cardLast4: "4242", savedMethod: true },
            { txnNo: "TXN0", status: "FAILED", failCode: "CARD_DECLINED" },
          ],
          flows: [{ flowNo: "FL1", type: "FEE", direction: -1, amount: { amount: "3.48" }, provider: "stripe", reconciled: true }],
          refunds: [{ refundNo: "RF9", bizType: "DUPLICATE_PAYMENT", bizNo: "TXN2", amount: { amount: "1.00" }, status: "SUCCEEDED" }],
        },
      },
      {
        path: "/api/admin/v1/payment/orders",
        body: { items: [{ payNo: "PAY1", parentOrderNo: "PO1", status: "PAID", amount: { amount: "109.59" }, attemptCount: 1 }], total: 1 },
      },
    );
    renderPage(<PaymentOpsPage />);
    fireEvent.click(await screen.findByRole("tab", { name: "支付单" }));
    fireEvent.change(await screen.findByLabelText("支付关键字"), { target: { value: "TXN1" } });
    fireEvent.keyDown(screen.getByLabelText("支付关键字"), { key: "Enter", code: "Enter" });
    await waitFor(() => expect(calls.some((c) => c.path.includes("/payment/orders?") && c.path.includes("keyword=TXN1"))).toBe(true));
    fireEvent.click(await screen.findByRole("button", { name: "PAY1" }));
    const drawer = await lastDialog();
    expect(await within(drawer).findByText("visa ••4242")).toBeTruthy();
    // 尝试状态、失败原因、流水类型、退款业务走字典（变更 iteration-5 #758）
    expect(within(drawer).getByText("手续费")).toBeTruthy();
    expect(within(drawer).getByText("失败")).toBeTruthy();
    expect(within(drawer).getByText("卡被拒（CARD_DECLINED）")).toBeTruthy();
    expect(within(drawer).getByText("重复支付退款 TXN2")).toBeTruthy();
    expect(within(drawer).queryByText("FEE")).toBeNull();
    expect(within(drawer).queryByText("SUCCEEDED")).toBeNull();
  });

  it("支付尝试显示卡校验：地址 / 邮编 / 安全码 / 3DS 与责任转移，按结果着色；没有记录显示 —", async () => {
    serve(
      session(["payment:read"]),
      { path: "/api/admin/v1/payment/ops-counts", body: { failedRefunds: 0, offlinePending: 0 } },
      {
        path: "/api/admin/v1/payment/orders/PAY1",
        body: {
          order: { payNo: "PAY1" },
          transactions: [
            {
              txnNo: "TXN1",
              status: "SUCCEEDED",
              cardBrand: "visa",
              cardLast4: "4242",
              cardChecks: {
                avs: "PARTIAL",
                addressLine: "MATCH",
                postalCode: "NO_MATCH",
                avsRaw: "line1=pass;postal=fail",
                cvc: "MATCH",
                cvcRaw: "pass",
                threeDs: "AUTHENTICATED",
                liabilityShift: true,
                threeDsVersion: "2.2.0",
              },
            },
            { txnNo: "TXN0", status: "FAILED", failCode: "CARD_DECLINED" },
          ],
          flows: [],
          refunds: [],
        },
      },
      {
        path: "/api/admin/v1/payment/orders",
        body: { items: [{ payNo: "PAY1", parentOrderNo: "PO1", status: "PAID", amount: { amount: "25.00" }, attemptCount: 2 }], total: 1 },
      },
    );
    renderPage(<PaymentOpsPage />);
    fireEvent.click(await screen.findByRole("tab", { name: "支付单" }));
    fireEvent.click(await screen.findByRole("button", { name: "PAY1" }));
    const drawer = await lastDialog();
    expect(await within(drawer).findByText("卡校验")).toBeTruthy();
    const tag = (text: string) => within(drawer).getByText(text).closest(".ant-tag");
    expect(tag("地址：匹配")?.className).toContain("green");
    expect(tag("邮编：不匹配")?.className).toContain("red");
    expect(tag("安全码：匹配")?.className).toContain("green");
    expect(tag("3DS：已认证")?.className).toContain("green");
    expect(tag("责任已转移")?.className).toContain("green");
    // 失败尝试没有记录：显示 —
    const failedRow = within(drawer).getByText("TXN0").closest("tr") as HTMLElement;
    expect(within(failedRow).getAllByText("—").length).toBeGreaterThan(0);
  });
});

describe("渠道对账", () => {
  beforeEach(() => {
    calls.length = 0;
  });
  afterEach(() => {
    cleanup();
    vi.unstubAllGlobals();
  });

  const diff = (over: Record<string, unknown> = {}) => ({
    id: "31",
    provider: "stripe",
    day: "2026-11-20",
    diffType: "CHANNEL_ONLY",
    flowType: "ADJUSTMENT",
    channelRef: "txn_a1",
    channelAmount: { amount: "-2.00" },
    status: "OPEN",
    ...over,
  });

  it("手动对账并提交差异处置，待复核的可以复核", async () => {
    serve(
      session(["payment:read", "payment:reconcile"]),
      { path: "/api/admin/v1/payment/reconcile/counts", body: { open: 1, resolving: 1, pendingNextDay: 0 } },
      { path: "/api/admin/v1/payment/reconcile/batches", body: { items: [{ provider: "stripe", day: "2026-11-20", status: "RECONCILED", lineCount: 4 }], total: 1 } },
      { method: "POST", path: "/api/admin/v1/payment/reconcile/runs", body: { provider: "stripe", day: "2026-11-20", lineCount: 4, diffCount: 1, autoCount: 1 } },
      { method: "POST", path: "/api/admin/v1/payment/reconcile/diffs/31/resolve", body: diff({ status: "RESOLVING" }) },
      { method: "POST", path: "/api/admin/v1/payment/reconcile/diffs/32/review", body: diff({ id: "32", status: "RESOLVED" }) },
      { path: "/api/admin/v1/payment/reconcile/diffs?status=RESOLVING", body: { items: [diff({ id: "32", status: "RESOLVING", proposedStatus: "IGNORED", resolution: "radar fee" })], total: 1 } },
      { path: "/api/admin/v1/payment/reconcile/diffs", body: { items: [diff()], total: 1 } },
    );
    renderPage(<ReconcilePage />);
    expect(await screen.findByText("txn_a1")).toBeTruthy();
    fireEvent.click(await screen.findByRole("button", { name: "手动对账" }));
    await waitFor(() =>
      expect(calls.find((c) => c.method === "POST" && c.path.endsWith("/reconcile/runs"))?.body).toEqual({
        provider: "stripe",
        day: utcYesterday(),
      }),
    );
    // 迭代 5 切片 5E：可选 PayPal 渠道手动对账
    fireEvent.click(screen.getByText("PayPal"));
    fireEvent.click(await screen.findByRole("button", { name: /手动对账/ }));
    await waitFor(() =>
      expect(calls.filter((c) => c.method === "POST" && c.path.endsWith("/reconcile/runs")).at(-1)?.body).toEqual({
        provider: "paypal",
        day: utcYesterday(),
      }),
    );
    fireEvent.click(await screen.findByRole("button", { name: /处\s*置/ }));
    const modal = await lastDialog();
    fireEvent.click(within(modal).getByLabelText("忽略（如渠道侧调整、测试数据）"));
    fireEvent.change(within(modal).getByLabelText("处置说明"), { target: { value: "Radar fee" } });
    fireEvent.click(within(modal).getByRole("button", { name: "提交复核" }));
    await waitFor(() =>
      expect(calls.find((c) => c.method === "POST" && c.path.endsWith("/diffs/31/resolve"))?.body).toEqual({
        ignore: true,
        resolution: "Radar fee",
      }),
    );
    fireEvent.click(screen.getByText("待复核", { selector: ".ant-segmented-item-label" }));
    fireEvent.click(await screen.findByRole("button", { name: "复核通过" }));
    await waitFor(() =>
      expect(calls.find((c) => c.method === "POST" && c.path.endsWith("/diffs/32/review"))?.body).toEqual({ approved: true }),
    );
  });

  it("utcYesterday 按 UTC 日计算", () => {
    expect(utcYesterday(new Date("2026-11-21T02:00:00Z"))).toBe("2026-11-20");
  });
});

describe("支付与退款：从订单详情跳入", () => {
  beforeEach(() => {
    calls.length = 0;
  });
  afterEach(() => {
    cleanup();
    vi.unstubAllGlobals();
  });

  it("?tab=orders&keyword= 打开支付单页签并按父单号查", async () => {
    serve(
      { path: "/api/admin/v1/payment/ops-counts", body: { failedRefunds: 0, offlinePending: 0 } },
      { path: "/api/admin/v1/payment/refunds", body: { items: [], total: 0 } },
      { path: "/api/admin/v1/payment/orders", body: { items: [], total: 0 } },
    );
    renderPage(<PaymentOpsPage />, "/payment/ops?tab=orders&keyword=P1");
    await waitFor(() => expect(calls.some((c) => c.path.includes("/payment/orders?") && c.path.includes("keyword=P1"))).toBe(true));
    expect(calls.some((c) => c.path.includes("/payment/refunds?") && c.path.includes("keyword=P1"))).toBe(false);
  });
});
