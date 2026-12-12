import { cleanup, fireEvent, screen, waitFor } from "@testing-library/react";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { calls, renderPage, serve } from "../../test-utils";
import { FinanceReportsPage, siteToday, shiftDay } from "./FinanceReportsPage";
import { ReconciliationPage } from "./ReconciliationPage";

const usd = (amount: string) => ({ amount, currency: "USD" });
const check = (item: string, matched: boolean) => ({
  item,
  orderSide: usd("10.00"),
  ledgerSide: usd(matched ? "10.00" : "9.00"),
  difference: usd(matched ? "0.00" : "-1.00"),
  matched,
});

describe("财务报表", () => {
  beforeEach(() => {
    calls.length = 0;
  });
  afterEach(() => {
    cleanup();
    vi.unstubAllGlobals();
  });

  it("工具函数按洛杉矶业务日计算", () => {
    expect(siteToday(new Date("2026-12-11T07:30:00Z"))).toBe("2026-12-10");
    expect(shiftDay("2026-12-01", -1)).toBe("2026-11-30");
  });

  it("按州销售税、按日收入与退款、账本科目余额与 CSV 下载", async () => {
    serve(
      {
        path: "/api/admin/v1/reports/finance/sales-tax",
        body: {
          granularity: "MONTH",
          rows: [
            {
              period: "2026-12",
              state: "CO",
              orders: 3,
              taxableSales: usd("79.98"),
              exemptSales: usd("0.00"),
              taxCollected: usd("6.47"),
              regulatoryFee: usd("0.28"),
              taxRefunded: usd("1.03"),
              regulatoryFeeRefunded: usd("0.00"),
              netTax: usd("5.72"),
              estimatedOrders: 1,
              recalcPending: 1,
              recalcDifference: usd("0.00"),
            },
            { period: "2026-12", state: "", orders: 1, netTax: usd("0.00") },
          ],
          checks: [check("代收税额", true), check("退款冲回", false)],
        },
      },
      {
        path: "/api/admin/v1/reports/finance/daily-revenue",
        body: {
          rows: [{ businessDay: "2026-12-10", paidOrders: 2, revenueRecognized: usd("79.98"), deferredClosing: usd("12.34") }],
          checks: [check("订单实付", true)],
        },
      },
      {
        path: "/api/admin/v1/reports/finance/ledger-balances",
        body: {
          rows: [{ accountCode: "DEFERRED_REVENUE", accountName: "合同负债", opening: usd("0.00"), debit: usd("1.00"), credit: usd("2.00"), closing: usd("-1.00") }],
          totalDebit: usd("100.00"),
          totalCredit: usd("100.00"),
          closingTotal: usd("0.00"),
          balanced: true,
        },
      },
    );
    renderPage(<FinanceReportsPage />);
    expect(await screen.findByText("5.72")).toBeTruthy();
    expect(screen.getByText("未知")).toBeTruthy();
    expect(screen.getByText("不一致")).toBeTruthy();
    const today = siteToday();
    const from = shiftDay(today, -6);
    expect(calls.some((c) => c.path === `/api/admin/v1/reports/finance/sales-tax?from=${from}&to=${today}&granularity=MONTH`)).toBe(true);
    expect(screen.getByText("下载 CSV").closest("a")?.getAttribute("href")).toBe(
      `/api/admin/v1/reports/finance/sales-tax.csv?from=${from}&to=${today}&granularity=MONTH`,
    );

    fireEvent.click(screen.getByText("按日"));
    await waitFor(() => expect(calls.some((c) => c.path.includes("granularity=DAY"))).toBe(true));

    fireEvent.change(screen.getByLabelText("开始日期"), { target: { value: "2026-12-01" } });
    await waitFor(() => expect(calls.some((c) => c.path.includes("from=2026-12-01"))).toBe(true));

    fireEvent.click(screen.getByText("按日收入与退款"));
    expect(await screen.findByText("12.34")).toBeTruthy();

    fireEvent.click(screen.getByText("账本科目余额"));
    expect(await screen.findByText("合同负债")).toBeTruthy();
    expect(screen.getByText("借贷平衡")).toBeTruthy();
  });

  it("按支付方式拆分（迭代 5 切片 5E）：每日行、期间合计与 CSV", async () => {
    serve(
      { path: "/api/admin/v1/reports/finance/sales-tax", body: { rows: [], checks: [] } },
      {
        path: "/api/admin/v1/reports/finance/payment-methods",
        body: {
          rows: [
            { businessDay: "2026-12-10", provider: "paypal", method: "PAYPAL", payments: 2, collected: usd("115.00"), refunded: usd("30.00"), fees: usd("4.99"), disputes: usd("0.00"), net: usd("80.01") },
          ],
          totals: [
            { provider: "paypal", method: "PAYPAL", payments: 2, collected: usd("115.00"), refunded: usd("30.00"), fees: usd("4.99"), disputes: usd("0.00"), net: usd("80.01") },
            { provider: "stripe", method: "APPLE_PAY", payments: 1, collected: usd("10.00"), refunded: usd("0.00"), fees: usd("0.59"), disputes: usd("0.00"), net: usd("9.41") },
          ],
        },
      },
    );
    renderPage(<FinanceReportsPage />);
    fireEvent.click(await screen.findByRole("tab", { name: "按支付方式" }));
    expect(await screen.findAllByText("80.01")).toHaveLength(2);
    expect(screen.getByText("期间合计")).toBeTruthy();
    expect(screen.getByText("Apple Pay")).toBeTruthy();
    expect(screen.getAllByText("PayPal").length).toBeGreaterThan(0);
    const link = screen.getAllByRole("link", { name: "下载 CSV" }).find((a) => a.getAttribute("href")?.includes("payment-methods"));
    expect(link?.getAttribute("href")).toMatch(/^\/api\/admin\/v1\/reports\/finance\/payment-methods\.csv\?from=/);
    await waitFor(() => expect(calls.some((c) => c.path.startsWith("/api/admin/v1/reports/finance/payment-methods"))).toBe(true));
  });

  it("借贷不平时禁用导出", async () => {
    serve(
      { path: "/api/admin/v1/reports/finance/sales-tax", body: { rows: [], checks: [] } },
      {
        path: "/api/admin/v1/reports/finance/ledger-balances",
        body: { rows: [], totalDebit: usd("1.00"), totalCredit: usd("2.00"), closingTotal: usd("-1.00"), balanced: false },
      },
    );
    renderPage(<FinanceReportsPage />);
    fireEvent.click(await screen.findByText("账本科目余额"));
    expect(await screen.findByText(/借贷不平：导出已禁用/)).toBeTruthy();
    fireEvent.change(screen.getByLabelText("结束日期"), { target: { value: "2026-12-31" } });
    await waitFor(() => expect(calls.some((c) => c.path.includes("to=2026-12-31"))).toBe(true));
  });
});

describe("每日对账", () => {
  beforeEach(() => {
    calls.length = 0;
  });
  afterEach(() => {
    cleanup();
    vi.unstubAllGlobals();
  });

  it("显示四项差异、连续零差异天数与最近汇总", async () => {
    serve({
      path: "/api/admin/v1/reports/reconciliation",
      body: {
        businessDay: "2026-12-10",
        snapshot: true,
        summary: { businessDay: "2026-12-10", consistencyDiffs: 1, amountDiffs: 1, taxRecalcDiffs: 1, eventsIncomplete: 0, totalDiffs: 3, zeroDiff: false },
        zeroDiffStreak: 0,
        consistencyDiffs: [{ checkNo: 10, orderNo: "S2", status: "OPEN", snapshot: "{\"status\":\"WAIT_SHIP\"}" }],
        amountDiffs: [{ checkCode: "COLLECT_FLOW", parentOrderNo: "P2", refNo: "", expected: usd("20.00"), actual: usd("0.00"), difference: usd("-20.00"), status: "OPEN" }],
        taxRecalcDiffs: [{ orderNo: "S9", shipToState: "CO", status: "COMMITTED", estimated: usd("6.00"), recalculated: usd("6.20"), difference: usd("0.20") }],
        recent: [
          { businessDay: "2026-12-10", totalDiffs: 3, zeroDiff: false },
          { businessDay: "2026-12-09", totalDiffs: 0, zeroDiff: true },
        ],
      },
    });
    renderPage(<ReconciliationPage />);
    expect(await screen.findByText("#10 售后已退款但退款单未成功")).toBeTruthy();
    // 核对项显示“说明（原码）”，差异与补算状态走字典（变更 iteration-5 #758）
    expect(screen.getByText("渠道收款流水 = 父单应付（COLLECT_FLOW）")).toBeTruthy();
    expect(screen.getAllByText("待处理").length).toBe(2);
    expect(screen.getByText("已提交")).toBeTruthy();
    expect(screen.queryByText("COMMITTED")).toBeNull();
    expect(screen.getByText("-20.00")).toBeTruthy();
    expect(screen.getByText("0.20")).toBeTruthy();
    expect(screen.getByText("3 项差异")).toBeTruthy();
    expect(screen.getByText("有差异")).toBeTruthy();
    expect(screen.getByText("来自每日汇总")).toBeTruthy();
    fireEvent.change(screen.getByLabelText("业务日"), { target: { value: "2026-12-01" } });
    await waitFor(() => expect(calls.some((c) => c.path === "/api/admin/v1/reports/reconciliation?businessDay=2026-12-01")).toBe(true));
  });

  it("零差异与现算提示", async () => {
    serve({
      path: "/api/admin/v1/reports/reconciliation",
      body: {
        businessDay: "2026-12-10",
        snapshot: false,
        summary: { businessDay: "2026-12-10", consistencyDiffs: 0, amountDiffs: 0, taxRecalcDiffs: 0, eventsIncomplete: 0, totalDiffs: 0, zeroDiff: true },
        zeroDiffStreak: 5,
        streakSince: "2026-12-05",
        consistencyDiffs: [{ checkNo: 99, orderNo: "S0", status: "OPEN", snapshot: "{}" }],
        amountDiffs: [],
        taxRecalcDiffs: [],
        recent: [],
      },
    });
    renderPage(<ReconciliationPage />);
    expect(await screen.findByText(/当天尚未汇总/)).toBeTruthy();
    expect(screen.getByText(/连续零差异自 2026-12-05 起/)).toBeTruthy();
    expect(screen.getAllByText("零差异").length).toBeGreaterThan(0);
    expect(screen.getByText("#99")).toBeTruthy();
  });
});
