import { cleanup, fireEvent, screen, waitFor, within } from "@testing-library/react";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { calls, lastDialog, renderPage, serve } from "../../test-utils";
import { ReviewsPage } from "./ReviewsPage";

const metrics = {
  window: { from: "2026-11-01T00:00:00Z", to: "2026-11-08T00:00:00Z", days: 7 },
  sales: { orders: 12, units: 14, revenue: "419.86", discount: "20.00", refunded: "0.00", chargebacks: 0 },
  margin: { basis: "revenue - discount - purchasePaid", amount: "180.00", rate: "0.4287" },
  traffic: { clicks: 88, funnelAvailable: false, note: "SELECTION_REVIEW_NOTE.FUNNEL_BY_PRODUCT_UNAVAILABLE" },
  channels: [
    { source: "pinterest", medium: "social", campaign: "bf2026", content: "pv_1a2b", postVariant: true, orders: "5", revenue: "150.00" },
    { source: "direct", medium: null, campaign: null, content: null, postVariant: false, orders: "7", revenue: "0.00" },
  ],
  aftersale: { aftersales: 1, returns: 1, notReceived: 0, disputes: 0, refunded: "29.99", returnRate: "0.0833", disputeRate: "0" },
  rating: { note: "SELECTION_REVIEW_NOTE.RATING_FAMILY_LEVEL", average: "4.5", count: 6 },
  supply: { available: 40, stockKnown: true, purchaseOrders: 12, stockouts: 0, claims: 0, purchasePaid: "219.86", purchaseUnits: 14, costChangeRatio: null, oosDays: 0 },
  trend: { direction: "UP", recentDaily: "1.2", baseDaily: "0.5" },
  expectation: { sales30dLow: "20", sales30dHigh: "40", conversionLow: "0.01", conversionHigh: "0.03", windowLow: "4.67", windowHigh: "9.33", verdict: "ABOVE" },
  peers: { count: 2, medianUnits: "6" },
  unavailable: ["review"],
};

const review = (over: Record<string, unknown>) => ({
  reviewId: "7001",
  listingId: "6001",
  decisionId: "5001",
  offerId: "4001",
  productId: "3001",
  title: "Desk A",
  imageUrl: "https://img.example.com/a.jpg",
  period: "D7",
  periodDays: 7,
  windowFrom: "2026-11-01T00:00:00Z",
  windowTo: "2026-11-08T00:00:00Z",
  bizDate: "2026-11-08",
  metricsJson: JSON.stringify(metrics),
  verdict: "ABOVE",
  aiStatus: "OK",
  aiRecommendation: "BOOST",
  aiRaw: "BOOST",
  guardCode: null,
  delistConditions: [],
  reasons: ["销量 14 件超过预期上沿 9.33。"],
  adjustments: { title: null, imageHint: null, priceHint: null },
  humanAction: null,
  actionStatus: null,
  actionResultJson: null,
  actionNote: null,
  actedBy: null,
  actedAt: null,
  outcomeLabel: null,
  imageOptions: ["https://img.example.com/a.jpg", "https://img.example.com/b.jpg"],
  createdAt: "2026-11-08T14:15:00Z",
  ...over,
});

const boost = review({});
const lamp = review({ reviewId: "7002", title: "Lamp C", aiStatus: "NOT_GENERATED", aiRecommendation: null, aiRaw: null, reasons: [] });
const mat = review({
  reviewId: "7003",
  title: "Mat B",
  period: "M2",
  periodDays: 60,
  verdict: "BELOW",
  aiRecommendation: "ADJUST",
  aiRaw: "ADJUST",
  adjustments: { title: "Better Mat B", imageHint: "白底图", priceHint: null },
});
const watch = review({ reviewId: "7004", title: "Chair D", aiRecommendation: "WATCH", aiRaw: "DELIST", guardCode: "DELIST_CONDITION_UNMET" });

const session = (permissions: string[]) => ({ path: "/api/admin/v1/session", body: { staffId: "2", displayName: "Ops", permissions } });

const routes = (enabled = true, perms = ["selection:read", "selection:manage"]) => [
  session(perms),
  { path: "/api/admin/v1/selection/reviews?", body: { enabled, items: [boost, lamp, mat, watch] } },
  { path: "/api/admin/v1/selection/reviews/7001", body: boost },
  { path: "/api/admin/v1/selection/reviews/7003", body: mat },
  { method: "POST", path: "/api/admin/v1/selection/reviews/7001/act", body: { ...boost, humanAction: "ADOPTED", actionStatus: "DONE" } },
  { method: "POST", path: "/api/admin/v1/selection/reviews/7003/act", body: { ...mat, humanAction: "ADOPTED", actionStatus: "DONE" } },
];

const postCall = (id: string) => calls.find((c) => c.method === "POST" && c.path === `/api/admin/v1/selection/reviews/${id}/act`);

describe("上架复盘", () => {
  beforeEach(() => {
    calls.length = 0;
  });
  afterEach(() => {
    cleanup();
    vi.unstubAllGlobals();
  });

  it("列出卡片：周期、对比预期、AI 建议、护栏；AI 未生成打标记", async () => {
    serve(...routes());
    renderPage(<ReviewsPage />);
    const desk = (await screen.findByText("Desk A")).closest("tr")!;
    expect(within(desk).getByText("第 7 天")).toBeTruthy();
    expect(within(desk).getByText("超出预期")).toBeTruthy();
    expect(within(desk).getByText("加推")).toBeTruthy();
    expect(within(screen.getByText("Lamp C").closest("tr")!).getByText("AI 复盘未生成")).toBeTruthy();
    const matRow = screen.getByText("Mat B").closest("tr")!;
    expect(within(matRow).getByText("第 60 天")).toBeTruthy();
    expect(within(matRow).getByText("低于预期下沿")).toBeTruthy();
    expect(within(screen.getByText("Chair D").closest("tr")!).getByText(/已改为观察/)).toBeTruthy();
    expect(calls.some((c) => c.path.startsWith("/api/admin/v1/selection/reviews?") && c.path.includes("status=PENDING"))).toBe(true);
  });

  it("详情展示指标分组；采纳加推带 adopt=true 与 Idempotency-Key", async () => {
    serve(...routes());
    renderPage(<ReviewsPage />);
    fireEvent.click(await screen.findByText("Desk A"));
    const drawer = await lastDialog();
    await within(drawer).findByText("销量 14 件超过预期上沿 9.33。");
    expect(within(drawer).getByText("帖子")).toBeTruthy();
    expect(within(drawer).getByText("$419.86")).toBeTruthy();
    expect(within(drawer).getByText("8.3% / 0.0%")).toBeTruthy();
    expect(within(drawer).getByText("按商品的曝光、详情页访问与加购暂不可得（分析漏斗只到全站）。")).toBeTruthy();
    expect(within(drawer).getByText("部分数据没取到：评分")).toBeTruthy();
    expect(within(drawer).getByText("4.67 – 9.33")).toBeTruthy();
    fireEvent.click(within(drawer).getByRole("button", { name: /^采\s*纳$/ }));
    await waitFor(() => expect(postCall("7001")).toBeTruthy());
    expect(postCall("7001")!.body).toEqual({ adopt: true });
    const init = vi
      .mocked(fetch)
      .mock.calls.find((c) => String(c[0]) === "/api/admin/v1/selection/reviews/7001/act" && c[1]?.method === "POST")![1]!;
    expect(new Headers(init.headers).get("Idempotency-Key")).toBeTruthy();
  });

  it("执行结果：回滚与失败原因显示为中文，不显示原始 JSON 与错误码 key", async () => {
    const acted = {
      ...mat,
      humanAction: "ADOPTED",
      actionStatus: "DONE",
      actionResultJson: JSON.stringify({ rollback: { title: "Old Mat B", mainImage: "https://img.example.com/old.jpg" }, reasonKey: "UNAVAILABLE" }),
    };
    serve(session(["selection:read"]), { path: "/api/admin/v1/selection/reviews/7003", body: acted }, ...routes(true, ["selection:read"]).slice(1));
    renderPage(<ReviewsPage />);
    fireEvent.click(await screen.findByText("Mat B"));
    const drawer = await lastDialog();
    expect(await within(drawer).findByText("恢复原标题：Old Mat B")).toBeTruthy();
    expect(within(drawer).getByText("服务暂时不可用，可稍后再试")).toBeTruthy();
    expect(within(drawer).queryByText(/\{"title"/)).toBeNull();
    expect(within(drawer).queryByText("UNAVAILABLE")).toBeNull();
  });

  it("采纳调整：弹窗可改标题、选主图后提交", async () => {
    serve(...routes());
    renderPage(<ReviewsPage />);
    fireEvent.click(await screen.findByText("Mat B"));
    const drawer = await lastDialog();
    await within(drawer).findByText("Better Mat B");
    fireEvent.click(within(drawer).getByRole("button", { name: /^采\s*纳$/ }));
    const modal = await waitFor(async () => {
      const d = await lastDialog();
      if (!within(d).queryByLabelText("新标题")) throw new Error("no modal");
      return d;
    });
    const input = within(modal).getByLabelText("新标题") as HTMLInputElement;
    expect(input.value).toBe("Better Mat B");
    fireEvent.change(input, { target: { value: "Best Mat B" } });
    fireEvent.click(within(modal).getByLabelText("图片 2"));
    fireEvent.click(within(modal).getByRole("button", { name: "提交修改建议" }));
    await waitFor(() => expect(postCall("7003")).toBeTruthy());
    expect(postCall("7003")!.body).toEqual({ adopt: true, title: "Best Mat B", mainImageUrl: "https://img.example.com/b.jpg" });
  });

  it("不采纳可填备注", async () => {
    serve(...routes());
    renderPage(<ReviewsPage />);
    fireEvent.click(await screen.findByText("Desk A"));
    const drawer = await lastDialog();
    fireEvent.click(await within(drawer).findByRole("button", { name: "不采纳" }));
    const modal = await waitFor(async () => {
      const d = await lastDialog();
      if (!within(d).queryByLabelText("备注")) throw new Error("no modal");
      return d;
    });
    fireEvent.change(within(modal).getByLabelText("备注"), { target: { value: "库存不够" } });
    fireEvent.click(within(modal).getByRole("button", { name: /确\s*认/ }));
    await waitFor(() => expect(postCall("7001")).toBeTruthy());
    expect(postCall("7001")!.body).toEqual({ adopt: false, note: "库存不够" });
  });

  it("开关关闭时提示且只读", async () => {
    serve(...routes(false));
    renderPage(<ReviewsPage />);
    expect(await screen.findByText("上架后复盘未开启")).toBeTruthy();
    fireEvent.click(screen.getByText("Desk A"));
    const drawer = await lastDialog();
    await within(drawer).findByText("销量 14 件超过预期上沿 9.33。");
    expect(within(drawer).queryByRole("button", { name: /^采\s*纳$/ })).toBeNull();
  });

  it("没有 selection:manage 时不显示操作", async () => {
    serve(...routes(true, ["selection:read"]));
    renderPage(<ReviewsPage />);
    await waitFor(() => expect(calls.some((c) => c.path === "/api/admin/v1/session")).toBe(true));
    fireEvent.click(await screen.findByText("Desk A"));
    const drawer = await lastDialog();
    await within(drawer).findByText("销量 14 件超过预期上沿 9.33。");
    expect(within(drawer).queryByRole("button", { name: "不采纳" })).toBeNull();
  });
});
