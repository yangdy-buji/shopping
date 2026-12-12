import { cleanup, fireEvent, screen, waitFor } from "@testing-library/react";
import type { ReactElement } from "react";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { useStaffSession } from "../../session";
import { calls, renderPage, serve } from "../../test-utils";
import { KbPage } from "./KbPage";
import { B2bReportsPage, businessDay, duration, percent } from "./ReportsPage";

/** 与 AdminLayout 一样等会话加载完再渲染页面：默认区间在首次渲染时按会话的时区定下（不等会话时会按缺省洛杉矶算，上海与洛杉矶不同日时失败）。 */
function AfterSession({ children }: { children: ReactElement }) {
  return useStaffSession().isPending ? null : children;
}

const BASE = "/api/admin/v1/b2b";
const stage = (status: string, current: number, reached: number) => ({ status, current, reached });
const report = (over: Record<string, unknown> = {}) => ({
  from: "2026-10-26",
  to: "2026-11-24",
  opportunities: {
    total: 10,
    other: 2,
    stages: [stage("NEW", 3, 10), stage("FOLLOWING", 2, 7), stage("QUOTED", 1, 4), stage("SAMPLING", 0, 2), stage("NEGOTIATING", 0, 2), stage("WON", 1, 1)],
    lost: 2,
    invalid: 1,
    sources: [
      { source: "FORM", total: 6, won: 0 },
      { source: "CHAT", total: 4, won: 1 },
    ],
    firstResponse: { responded: 7, waiting: 3, medianSeconds: 1800, p90Seconds: 9000 },
  },
  chats: { sessions: 20, aiSessions: 12, aiAnswered: 8, aiResolved: 6, handedOff: 3, messagesLeft: 5, reviewFlagged: 9, reviewNoVerdict: 2, fixedReplies: 4 },
  ai: { month: "2026-11", spentUsd: 12.345, limitUsd: 50, exhausted: false },
  ...over,
});

beforeEach(() => {
  calls.length = 0;
});
afterEach(() => {
  cleanup();
  vi.unstubAllGlobals();
});

describe("B2B 报表", () => {
  it("默认区间按会话给的站点业务日时区算（中国站上海）", async () => {
    serve({ path: "/api/admin/v1/session", body: { staffId: "1", permissions: [], siteCountry: "CN", siteBusinessZone: "Asia/Shanghai" } }, { path: `${BASE}/reports`, body: report() });
    renderPage(
      <AfterSession>
        <B2bReportsPage />
      </AfterSession>,
    );
    expect(await screen.findByText("商机漏斗")).toBeTruthy();
    const url = new URL(calls.find((c) => c.path.includes("/reports"))!.path, "http://x");
    expect(url.searchParams.get("to")).toBe(businessDay(Date.now(), "Asia/Shanghai"));
  });

  it("漏斗、来源、首次响应、聊天与 AI 花费；比率按口径算", async () => {
    serve({ path: `${BASE}/reports`, body: report() });
    renderPage(<B2bReportsPage />);
    expect(await screen.findByText("商机漏斗")).toBeTruthy();
    const rows = Array.from(document.querySelectorAll("tr")).map((r) => Array.from(r.children).map((c) => c.textContent));
    expect(rows).toContainEqual(["新", "3", "10", "100%", "—"].map((x, i) => (i === 0 ? rows.find((r) => r[1] === "3" && r[2] === "10")![0] : x)));
    expect(rows.some((r) => r[1] === "1" && r[2] === "4" && r[3] === "40%" && r[4] === "57.1%")).toBe(true);
    expect(rows.some((r) => r[1] === "4" && r[2] === "1" && r[3] === "25%")).toBe(true);
    expect(screen.getByText("30 分钟")).toBeTruthy();
    expect(screen.getByText("2.5 小时")).toBeTruthy();
    // AI 解决率 6 / 8，转人工率 3 / 12
    expect(screen.getByText("75%")).toBeTruthy();
    expect(screen.getAllByText("25%").length).toBeGreaterThan(0);
    expect(screen.getByText("AI 固定文案").closest(".ant-col")!.textContent).toContain("4");
    expect(screen.getByText("AI 复核拦下").closest(".ant-col")!.textContent).toContain("9");
    expect(screen.getByText(/另有 2 稿没拿到判定/)).toBeTruthy();
    expect(screen.getByText(/AI 花费（当月 2026-11/)).toBeTruthy();
    expect(screen.queryByText(/预算已用完/)).toBeNull();
    // 页面另会取员工会话（站点业务日时区），按路径找报表请求
    const url = new URL(calls.find((c) => c.path.includes("/reports"))!.path, "http://x");
    const days = (Date.parse(url.searchParams.get("to")!) - Date.parse(url.searchParams.get("from")!)) / 86_400_000;
    expect(days).toBe(29);
  });

  it("换日期重新取；开始晚于结束不请求；没有分母显示“—”；预算用完有提示", async () => {
    serve({
      path: `${BASE}/reports`,
      body: report({ chats: { sessions: 0, aiSessions: 0, aiAnswered: 0, aiResolved: 0, handedOff: 0, messagesLeft: 0 }, ai: { month: "2026-11", spentUsd: 50, limitUsd: 50, exhausted: true } }),
    });
    renderPage(<B2bReportsPage />);
    expect(await screen.findByText(/预算已用完/)).toBeTruthy();
    expect(screen.getAllByText("—").length).toBeGreaterThanOrEqual(2);
    fireEvent.change(screen.getByLabelText("开始日期"), { target: { value: "2026-01-05" } });
    await waitFor(() => expect(calls.at(-1)!.path).toContain("from=2026-01-05"));
    const n = calls.length;
    fireEvent.change(screen.getByLabelText("开始日期"), { target: { value: "2999-01-01" } });
    expect(await screen.findByText("开始日期不能晚于结束日期")).toBeTruthy();
    expect(calls).toHaveLength(n);
  });

  it("没有数据与出错", async () => {
    serve({ path: `${BASE}/reports`, body: report({ opportunities: { total: 0, other: 0, stages: [], sources: [], lost: 0, invalid: 0, firstResponse: { responded: 0, waiting: 0, medianSeconds: null, p90Seconds: null } } }) });
    renderPage(<B2bReportsPage />);
    expect(await screen.findByText("这段时间没有商机")).toBeTruthy();
    cleanup();
    serve({ path: `${BASE}/reports`, status: 400, body: { code: "COMMON_INVALID_ARGUMENT", message: "参数不正确" } });
    renderPage(<B2bReportsPage />);
    expect(await screen.findByText("参数不正确")).toBeTruthy();
  });

  it("时长、比率与业务日", () => {
    expect(duration(undefined)).toBe("—");
    expect(duration(90)).toBe("2 分钟");
    expect(duration(3 * 86_400)).toBe("3 天");
    expect(percent(1, 0)).toBe("—");
    expect(percent(1, 3)).toBe("33.3%");
    expect(businessDay(Date.parse("2026-11-25T07:59:00Z"))).toBe("2026-11-24");
    expect(businessDay(Date.parse("2026-11-25T08:00:00Z"))).toBe("2026-11-25");
  });
});

describe("知识库水位", () => {
  const size = (over: Record<string, unknown>) => ({ instructions: 1200, catalog: 30000, articles: 5000, total: 36200, limit: 60000, over: false, itemCount: 24, articleCount: 12, ...over });

  it("显示目录与知识库的估算；过线给提示", async () => {
    serve({ path: "/api/admin/v1/session", body: { staffId: "2", permissions: ["b2b:kb"] } }, { path: `${BASE}/kb/prompt-size`, body: size({}) }, { path: `${BASE}/kb`, body: [] });
    renderPage(<KbPage />);
    expect(await screen.findByText("AI 接待的系统提示约 36,200 token，提示线 60,000")).toBeTruthy();
    expect(screen.getByText(/已发布目录 24 个商品约 30,000，知识库 12 篇约 5,000/)).toBeTruthy();
    expect(screen.queryByText(/已超过提示线/)).toBeNull();
    cleanup();
    serve({ path: "/api/admin/v1/session", body: { staffId: "2", permissions: ["b2b:kb"] } }, { path: `${BASE}/kb/prompt-size`, body: size({ total: 61000, over: true }) }, { path: `${BASE}/kb`, body: [] });
    renderPage(<KbPage />);
    expect(await screen.findByText(/已超过提示线/)).toBeTruthy();
  });
});
