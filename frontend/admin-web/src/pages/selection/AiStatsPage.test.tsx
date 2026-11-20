import { cleanup, fireEvent, screen, waitFor, within } from "@testing-library/react";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { calls, renderPage, serve } from "../../test-utils";
import { AiStatsPage } from "./AiStatsPage";

const row = (over: Record<string, unknown>) => ({
  month: "2026-11",
  kind: "LISTING",
  recommendation: "LIST",
  total: 4,
  acted: 4,
  adopted: 3,
  adoptionRate: 0.75,
  aiEvaluated: 2,
  aiHits: 1,
  aiHitRate: 0.5,
  humanEvaluated: 0,
  humanHits: 0,
  humanHitRate: null,
  ...over,
});

const stats = {
  enabled: true,
  months: [
    row({}),
    row({ recommendation: "ALL", total: 5, acted: 5, adopted: 3, adoptionRate: 0.6 }),
    row({ kind: "REVIEW", recommendation: "DELIST", total: 3, acted: 2, adopted: 1, adoptionRate: 0.5, aiEvaluated: 1, aiHits: 1, aiHitRate: 1, humanEvaluated: 1, humanHits: 0, humanHitRate: 0 }),
  ],
  sources: [
    { sourceCode: "internal", evaluated: 4, met: 3, reliability: 0.75 },
    { sourceCode: "youtube", evaluated: 0, met: 0, reliability: null },
  ],
};

describe("AI 采纳率与命中率", () => {
  beforeEach(() => {
    calls.length = 0;
  });
  afterEach(() => {
    cleanup();
    vi.unstubAllGlobals();
  });

  it("上架决策与复盘两张表，比率一位小数，null 显示 -；来源可信度", async () => {
    serve({ path: "/api/admin/v1/selection/ai-stats", body: stats });
    renderPage(<AiStatsPage />);
    await screen.findByText("internal");
    const listing = screen.getByText("上架决策").closest(".ant-card")! as HTMLElement;
    const listRow = within(listing).getByText("建议上架").closest("tr")!;
    expect(within(listRow).getByText("75.0%")).toBeTruthy();
    expect(within(listRow).getByText("50.0%")).toBeTruthy();
    expect(within(listRow).getByText("-")).toBeTruthy();
    expect(within(within(listing).getByText("合计").closest("tr")!).getByText("60.0%")).toBeTruthy();
    const reviewCard = screen.getByText("复盘建议").closest(".ant-card")! as HTMLElement;
    const delist = within(reviewCard).getByText("建议下架").closest("tr")!;
    expect(within(delist).getByText("100.0%")).toBeTruthy();
    expect(within(delist).getByText("0.0%")).toBeTruthy();
    expect(within(screen.getByText("internal").closest("tr")!).getByText("75.0%")).toBeTruthy();
    expect(within(screen.getByText("youtube").closest("tr")!).getByText("-")).toBeTruthy();
    expect(calls.some((c) => c.path === "/api/admin/v1/selection/ai-stats?months=6")).toBe(true);
  });

  it("切换月份重新查询", async () => {
    serve({ path: "/api/admin/v1/selection/ai-stats", body: { ...stats, enabled: false } });
    renderPage(<AiStatsPage />);
    expect(await screen.findByText("上架后复盘未开启")).toBeTruthy();
    fireEvent.click(screen.getByText("近 12 个月"));
    await waitFor(() => expect(calls.some((c) => c.path === "/api/admin/v1/selection/ai-stats?months=12")).toBe(true));
  });
});
