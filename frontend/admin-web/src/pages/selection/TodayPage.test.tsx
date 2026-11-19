import { cleanup, fireEvent, screen, waitFor, within } from "@testing-library/react";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { calls, pick, renderPage, serve } from "../../test-utils";
import { TodayPage } from "./TodayPage";

const usd = (amount: string) => ({ amount, currency: "USD" });

const rec = (over: Record<string, unknown>) => ({
  candidateId: "9001",
  rank: 1,
  bizDate: "2026-11-19",
  topicId: "501",
  topicName: "standing desk",
  categoryId: "1203",
  title: "Desk A",
  imageUrl: "https://img.example.com/a.jpg",
  supplierId: "7",
  extProductId: "P1",
  extVariantId: "V1",
  sourceCost: usd("20.00"),
  shippingCost: usd("5.00"),
  landedCost: usd("28.10"),
  floorPrice: usd("35.00"),
  suggestedPrice: usd("49.99"),
  marginAmount: usd("21.89"),
  marginRate: 0.4379,
  total: 82.5,
  confidence: 0.8,
  sourceCount: 3,
  scoreVersion: "v1",
  dimensions: [{ code: "demand", score: 90, weight: 0.3, basisKey: "SELECTION_BASIS.demand", basisArgs: ["3", "2", "0.8"] }],
  reportStatus: "GENERATED",
  reportStatusKey: "SELECTION_REPORT_STATUS.GENERATED",
  outlook: "STRONG",
  aiRecommendation: "LIST",
  notes: [],
  ...over,
});

const items = [
  rec({ candidateId: "9003", rank: 3, title: "Lamp C", categoryId: "1300", marginRate: 0.12, total: 61, reportStatus: "NOT_GENERATED", outlook: null, aiRecommendation: null }),
  rec({ candidateId: "9001", rank: 1, title: "Desk A" }),
  rec({ candidateId: "9002", rank: 2, title: "Mat B", marginRate: 0.3, total: 70, outlook: "PROMISING", aiRecommendation: "WATCH", imageUrl: "http://img.example.com/b.jpg" }),
];

const run = {
  bizDate: "2026-11-19",
  step: "REPORT",
  status: "SUCCEEDED",
  clusterMode: "RULE",
  scoreVersion: "v1",
  signalCount: 120,
  topicCount: 14,
  candidateCount: 40,
  filteredCount: 25,
  recommendedCount: 3,
  reportCount: 2,
  attempts: 1,
  lastError: null,
  startedAt: "2026-11-19T10:00:00Z",
  finishedAt: "2026-11-19T10:20:00Z",
};

const listings = [
  {
    decisionId: "8001",
    candidateId: "9010",
    title: "Chair Z",
    price: usd("59.00"),
    stockCap: 20,
    status: "FAILED",
    currentStep: "LISTING_SUBMIT",
    lastError: "LISTING_SUBMIT SEL_LISTING_CONTENT_BLOCKED: Made in USA",
    nextRetryAt: null,
    createdBy: "2",
    createdAt: "2026-11-19T11:00:00Z",
    steps: [],
  },
];

const routes = (listingEnabled = true) => [
  { path: "/api/admin/v1/selection/today", body: { enabled: true, listingEnabled, bizDate: "2026-11-19", run, items } },
  { path: "/api/admin/v1/selection/listings", body: listings },
];

const titles = () => screen.getAllByRole("row").slice(1).map((r) => within(r).queryByText(/Desk A|Mat B|Lamp C/)?.textContent).filter(Boolean);

describe("今日推荐", () => {
  beforeEach(() => {
    calls.length = 0;
  });
  afterEach(() => {
    cleanup();
    vi.unstubAllGlobals();
  });

  it("按名次排序显示，带流水线摘要；AI 报告未生成打标记；货源图只放 https", async () => {
    serve(...routes());
    renderPage(<TodayPage />);
    await screen.findByText("Desk A");
    expect(titles()).toEqual(["Desk A", "Mat B", "Lamp C"]);
    expect(screen.getByText("120 / 14")).toBeTruthy();
    const lamp = screen.getByText("Lamp C").closest("tr")!;
    expect(within(lamp).getByText("AI 报告未生成")).toBeTruthy();
    const desk = screen.getByText("Desk A").closest("tr")!;
    expect(within(desk).getByText("前景强")).toBeTruthy();
    expect(within(desk).getByText("建议上架")).toBeTruthy();
    expect(within(desk).getByText("43.8%")).toBeTruthy();
    expect(within(desk).getByText("$28.10")).toBeTruthy();
    expect(desk.querySelector("img")?.getAttribute("src")).toBe("https://img.example.com/a.jpg");
    expect(screen.getByText("Mat B").closest("tr")!.querySelector("img")).toBeNull();
    expect(screen.queryByText("一键上架未开启，只能观察 / 驳回")).toBeNull();
  });

  it("按最低毛利率与类目筛选后行数变化", async () => {
    serve(...routes());
    renderPage(<TodayPage />);
    await screen.findByText("Desk A");
    expect(screen.getByText("共 3 条")).toBeTruthy();
    fireEvent.change(screen.getByLabelText("最低毛利率 %"), { target: { value: "25" } });
    await waitFor(() => expect(titles()).toEqual(["Desk A", "Mat B"]));
    expect(screen.getByText("共 2 条")).toBeTruthy();
    fireEvent.change(screen.getByLabelText("最低毛利率 %"), { target: { value: "" } });
    await waitFor(() => expect(titles()).toHaveLength(3));
    await pick("类目", "1300");
    await waitFor(() => expect(titles()).toEqual(["Lamp C"]));
  });

  it("一键上架未开启时提示；点行进入候选详情", async () => {
    serve(...routes(false));
    renderPage(<TodayPage />, "/", { "/selection/candidates/:id": "detail-page" });
    expect(await screen.findByText("一键上架未开启，只能观察 / 驳回")).toBeTruthy();
    fireEvent.click(screen.getByText("Mat B"));
    expect(await screen.findByText("detail-page")).toBeTruthy();
  });

  it("上架进度页签列出流程、失败原因与当前步骤", async () => {
    serve(...routes());
    renderPage(<TodayPage />);
    await screen.findByText("Desk A");
    fireEvent.click(screen.getByRole("tab", { name: "上架进度" }));
    const row = (await screen.findByText("Chair Z")).closest("tr")!;
    expect(within(row).getByText("失败")).toBeTruthy();
    expect(within(row).getByText("发品提交")).toBeTruthy();
    expect(within(row).getByText("发品提交 · 上架文案命中内容红线，请修改后重试。 Made in USA")).toBeTruthy();
    expect(calls.some((c) => c.path.startsWith("/api/admin/v1/selection/listings?") && c.path.includes("limit=50"))).toBe(true);
  });
});
