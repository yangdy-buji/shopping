import { cleanup, fireEvent, screen, waitFor } from "@testing-library/react";
import { afterEach, describe, expect, it, vi } from "vitest";
import { calls, pick, renderPage, serve } from "../test-utils";
import { DashboardPage, money, percent, TODO_SHOW_ALL_KEY } from "./DashboardPage";

afterEach(() => {
  cleanup();
  localStorage.clear();
  vi.unstubAllGlobals();
});

const m = (amount: string) => ({ amount, currency: "USD" });

describe("工作台（变更 iteration-4 #386、#387）", () => {
  it("按分组展示待办与跳转、不可用来源显示 —、经营指标与类目下钻", async () => {
    serve({
      path: "/api/admin/v1/dashboard",
      body: {
        todos: [
          { type: "LABEL_FAILED", group: "WAREHOUSE", title: "打单异常", count: 3, link: "/fulfillment/shipping" },
          { type: "STOCK_LOW", group: "OPS", title: "库存预警", count: null, link: "/inventory?lowStock=1" },
          { type: "CASE_UNASSIGNED", group: "CS", title: "待分配工单", count: 0, link: "/cs/cases" },
        ],
        metrics: {
          businessDay: "2026-11-03",
          today: { gmv: m("1234.50"), paidAmount: m("1200.00"), paidOrders: 7, buyers: 6, refundAmount: m("20.00"), paySuccessRate: "0.8750", refundRate: "0.0167" },
          last7Days: { gmv: m("5000.00"), paidOrders: 30, paySuccessRate: null, refundRate: null },
          daily: [{ businessDay: "2026-11-03", gmv: m("1234.50"), paidOrders: 7, refundAmount: m("20.00") }],
          topCategories: [
            { categoryId: "11", categoryName: "Keyboards", gmv: m("900.00"), paidOrders: 4, refundAmount: m("0.00") },
            { categoryId: "0", categoryName: null, gmv: m("10.00"), paidOrders: 1, refundAmount: m("0.00") },
          ],
        },
      },
    });
    renderPage(<DashboardPage />);
    expect(await screen.findByText("待办 · 履约与仓储")).toBeTruthy();
    expect(screen.getByRole("link", { name: "打单异常" }).getAttribute("href")).toBe("/fulfillment/shipping");
    expect(screen.getByTitle("暂时无法统计")).toBeTruthy();
    // 0 条的待办默认收起（后台验收 2026-12-18 D6），“显示全部”后出现，选择记在本浏览器
    expect(screen.queryByText("待办 · 客服与售后")).toBeNull();
    fireEvent.click(screen.getByText("显示全部（另有 1 项为 0）"));
    expect(screen.getByText("待办 · 客服与售后")).toBeTruthy();
    expect(localStorage.getItem(TODO_SHOW_ALL_KEY)).toBe("1");
    fireEvent.click(screen.getByText("只看待处理"));
    expect(screen.queryByText("待办 · 客服与售后")).toBeNull();
    expect(screen.queryByText("待办 · 资金与对账")).toBeNull();
    expect(screen.getAllByText("$1,234.50").length).toBeGreaterThan(0);
    expect(screen.getByText("87.5%")).toBeTruthy();
    expect(screen.getByText("Keyboards")).toBeTruthy();
    expect(screen.getByText("未知类目（0）")).toBeTruthy();
  });

  it("经营指标按业务身份筛选（平台 SPI A7）：带 bizCode 重新加载，清空恢复全部", async () => {
    calls.length = 0;
    serve({
      path: "/api/admin/v1/dashboard",
      body: {
        todos: [],
        bizIdentities: [
          { code: "vsmall.2c", name: "VSmall 2C" },
          { code: "self.vsmall.2c", name: "Self-operated" },
        ],
        metrics: { businessDay: "2026-11-17", today: { paidOrders: 2 }, last7Days: { paidOrders: 5 }, daily: [], topCategories: [] },
      },
    });
    renderPage(<DashboardPage />);
    expect(await screen.findByText("近 7 日")).toBeTruthy();
    expect(calls.map((c) => c.path)).toContain("/api/admin/v1/dashboard");
    await pick("按业务身份筛选经营指标", "Self-operated · self.vsmall.2c");
    await waitFor(() =>
      expect(calls.map((c) => c.path)).toContain("/api/admin/v1/dashboard?bizCode=self.vsmall.2c"),
    );
    // 测试单缺省不含，打开开关才带 includeTest（变更 iteration-5 #1056）
    fireEvent.click(screen.getByRole("switch", { name: "包含测试单" }));
    await waitFor(() =>
      expect(calls.map((c) => c.path)).toContain("/api/admin/v1/dashboard?bizCode=self.vsmall.2c&includeTest=true"),
    );
  });

  it("没有待办与指标权限、加载失败", async () => {
    serve({ path: "/api/admin/v1/dashboard", body: { todos: [], metrics: null } });
    renderPage(<DashboardPage />);
    expect(await screen.findByText("暂无与你的权限相关的待办")).toBeTruthy();
    expect(screen.queryByText("近 7 日")).toBeNull();
    cleanup();
    serve({ path: "/api/admin/v1/dashboard", status: 500, body: { code: "COMMON_INTERNAL", message: "boom" } });
    renderPage(<DashboardPage />);
    expect(await screen.findByRole("alert")).toBeTruthy();
  });

  it("格式化", () => {
    expect(money(undefined)).toBe("—");
    expect(money(m("5"))).toBe("$5.00");
    expect(percent(null)).toBe("—");
    expect(percent("0.25")).toBe("25.0%");
  });
});
