import { cleanup, fireEvent, screen, waitFor, within } from "@testing-library/react";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { calls, renderPage, serve } from "../../test-utils";
import { PostPerformancePage, siteDay } from "./PostPerformancePage";

const metrics = (over: Record<string, unknown> = {}) => ({
  impressions: 1200,
  engagements: 45,
  platformClicks: 0,
  saves: 0,
  linkClicks: 7,
  sessions: 3,
  orders: "2",
  revenue: "55.50",
  margin: null,
  currency: "USD",
  couponRedemptions: 1,
  couponOrders: 0,
  ...over,
});

const rows = [
  {
    postId: "1",
    title: "Neck fan summer",
    topic: "Stay cool",
    status: "PUBLISHED",
    campaignCode: "summer26",
    productIds: ["511"],
    metrics: metrics(),
    variants: [
      { variantId: "11", postId: "1", platform: "FACEBOOK", utmContent: "pv_b", publishStatus: "PUBLISHED", couponCode: "VSAB12CD", metrics: metrics() },
    ],
  },
  {
    postId: "2",
    title: "Mug",
    topic: "Mugs",
    status: "SCHEDULED",
    productIds: [],
    metrics: metrics({ linkClicks: 3, orders: "1", revenue: "22.00", impressions: 0, couponRedemptions: 0 }),
    variants: [],
  },
];

describe("帖子效果（平台 SPI G4）", () => {
  beforeEach(() => {
    calls.length = 0;
  });
  afterEach(() => {
    cleanup();
    vi.unstubAllGlobals();
  });

  it("按帖子显示曝光、点击、订单、销售额；展开看各变体与券码", async () => {
    serve(
      { path: "/api/admin/v1/growth/campaigns", body: [] },
      { path: "/api/admin/v1/growth/performance", body: rows },
    );
    renderPage(<PostPerformancePage />);
    const row = (await screen.findByText("Neck fan summer")).closest("tr") as HTMLElement;
    expect(within(row).getByText("1200")).toBeTruthy();
    expect(within(row).getByText("7")).toBeTruthy();
    expect(within(row).getByText("$55.50")).toBeTruthy();
    const second = screen.getByText("Mug").closest("tr") as HTMLElement;
    expect(within(second).getByText("$22.00")).toBeTruthy();
    const q = calls.find((c) => c.path.startsWith("/api/admin/v1/growth/performance"))!;
    expect(q.path).toContain("model=LAST_NON_DIRECT");
    expect(q.path).toContain(`to=${siteDay(new Date())}`);
    fireEvent.click(within(row).getByRole("button", { name: /展开|Expand row/ }));
    expect(await screen.findByText("VSAB12CD")).toBeTruthy();
    expect(screen.getByText("pv_b")).toBeTruthy();
  });

  it("改日期重新查询", async () => {
    serve(
      { path: "/api/admin/v1/growth/campaigns", body: [] },
      { path: "/api/admin/v1/growth/performance", body: [] },
    );
    renderPage(<PostPerformancePage />);
    // 日期区间改为 AntD RangePicker（UX 第二轮 #31）：在开始日期框输入后回车提交
    const start = await screen.findByPlaceholderText("开始日期");
    fireEvent.mouseDown(start);
    fireEvent.focus(start);
    fireEvent.change(start, { target: { value: "2026-11-01" } });
    fireEvent.keyDown(start, { key: "Enter", code: "Enter", keyCode: 13 });
    const end = screen.getByPlaceholderText("结束日期");
    fireEvent.keyDown(end, { key: "Enter", code: "Enter", keyCode: 13 });
    fireEvent.blur(end);
    await waitFor(() => expect(calls.some((c) => c.path.includes("from=2026-11-01"))).toBe(true));
  });

  it("洛杉矶业务日", () => {
    expect(siteDay(new Date("2026-11-20T06:00:00Z"))).toBe("2026-11-19");
    expect(siteDay(new Date("2026-11-20T09:00:00Z"))).toBe("2026-11-20");
  });
});
