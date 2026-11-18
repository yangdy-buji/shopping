import { cleanup, fireEvent, screen, waitFor, within } from "@testing-library/react";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { calls, renderPage, serve } from "../../test-utils";
import { ShortLinksPage } from "./ShortLinksPage";
import { TrafficPage } from "./TrafficPage";

const session = (permissions: string[]) => ({ path: "/api/admin/v1/session", body: { staffId: "2", displayName: "Ops", permissions } });

const channels = [
  {
    source: "pinterest",
    medium: "social",
    campaign: "",
    content: "",
    clicks: 7,
    sessions: 3,
    orders: "2",
    revenue: "65.00",
    margin: "30.00",
    marginOrders: "1",
    newCustomers: 1,
    currency: "USD",
  },
  {
    source: "instagram",
    medium: "social",
    campaign: "",
    content: "",
    clicks: 0,
    sessions: 2,
    orders: "1.500000",
    revenue: "30.50",
    margin: null,
    marginOrders: "0",
    newCustomers: 0,
    currency: "USD",
  },
];

const daily = [
  { date: "2026-11-15", clicks: 1, sessions: 2, orders: "1", revenue: "10.00" },
  { date: "2026-11-16", clicks: 6, sessions: 3, orders: "2", revenue: "85.50" },
];

const selfReported = [
  { answer: "SKIPPED", autoSource: "direct", orders: 2, revenue: "42.00" },
  { answer: "FRIEND", autoSource: "pinterest", orders: 1, revenue: "40.00" },
  { answer: "FRIEND", autoSource: "", orders: 1, revenue: "0" },
];

describe("流量分析", () => {
  beforeEach(() => {
    calls.length = 0;
  });
  afterEach(() => {
    cleanup();
    vi.unstubAllGlobals();
  });

  it("渠道表：点击、访问、订单、销售额、毛利（部分已发货标注）与新客；线性订单数去掉多余的 0", async () => {
    serve(
      session(["analytics:read"]),
      { path: "/api/admin/v1/analytics/channels", body: channels },
      { path: "/api/admin/v1/analytics/daily", body: daily },
      { path: "/api/admin/v1/analytics/self-reported", body: selfReported },
      { path: "/api/admin/v1/analytics/funnel", body: { connected: false, steps: [] } },
    );
    renderPage(<TrafficPage />);
    const pin = (await screen.findByText("pinterest")).closest("tr")!;
    expect(within(pin).getByText("65.00")).toBeTruthy();
    expect(within(pin).getByText("部分")).toBeTruthy();
    expect(within(pin).getByText(/30\.00/)).toBeTruthy();
    const ig = screen.getByText("instagram").closest("tr")!;
    expect(within(ig).getByText("1.5")).toBeTruthy();
    expect(within(ig).getAllByText("-").length).toBeGreaterThan(0);
    // 折线：每个点带标题
    expect(screen.getByRole("img", { name: "每日销售额" }).querySelectorAll("circle")).toHaveLength(2);
    // 自报来源按答案分组，并列自动归因
    expect(screen.getByText("朋友推荐")).toBeTruthy();
    expect(screen.getByText("pinterest 1")).toBeTruthy();
    expect(screen.getByText("未归因 1")).toBeTruthy();
    // 漏斗未接入
    expect(screen.getByText("未接入")).toBeTruthy();
    const first = calls.find((c) => c.path.startsWith("/api/admin/v1/analytics/channels"))!;
    expect(first.path).toContain("model=LAST_NON_DIRECT");
    expect(first.path).toContain("level=SOURCE");
  });

  it("切换模型与层级重新查询，活动层级多出活动列", async () => {
    serve(
      session(["analytics:read"]),
      { path: "/api/admin/v1/analytics/channels", body: channels },
      { path: "/api/admin/v1/analytics/daily", body: daily },
      { path: "/api/admin/v1/analytics/self-reported", body: [] },
      { path: "/api/admin/v1/analytics/funnel", body: { connected: false, steps: [] } },
    );
    renderPage(<TrafficPage />);
    await screen.findByText("pinterest");
    fireEvent.click(screen.getByText("线性"));
    fireEvent.click(screen.getByText("活动"));
    await waitFor(() =>
      expect(calls.some((c) => c.path.includes("model=LINEAR") && c.path.includes("level=CAMPAIGN"))).toBe(true),
    );
    expect(await screen.findByRole("columnheader", { name: "活动" })).toBeTruthy();
  });

  it("接口 403 时显示错误", async () => {
    serve(
      session([]),
      { path: "/api/admin/v1/analytics/channels", status: 403, body: { code: "AUTH_FORBIDDEN", message: "Forbidden" } },
      { path: "/api/admin/v1/analytics/daily", status: 403, body: { code: "AUTH_FORBIDDEN", message: "Forbidden" } },
      { path: "/api/admin/v1/analytics/self-reported", status: 403, body: { code: "AUTH_FORBIDDEN", message: "Forbidden" } },
      { path: "/api/admin/v1/analytics/funnel", status: 403, body: { code: "AUTH_FORBIDDEN", message: "Forbidden" } },
    );
    renderPage(<TrafficPage />);
    expect(await screen.findByRole("alert")).toBeTruthy();
  });
});

describe("短链", () => {
  afterEach(() => {
    cleanup();
    vi.unstubAllGlobals();
    calls.length = 0;
  });

  const links = [
    {
      id: "101",
      code: "aB12cd",
      shortUrl: "https://go.example.test/aB12cd",
      targetUrl: "https://www.example.test/p/1",
      utmSource: "instagram",
      utmCampaign: "bf",
      status: "ACTIVE",
      clicks: 12,
      botClicks: 3,
      createdAt: "2026-11-17T10:00:00Z",
    },
    { id: "102", code: "zz99yy", shortUrl: "https://go.example.test/zz99yy", targetUrl: "https://www.example.test/", status: "DISABLED", clicks: 0, botClicks: 0 },
  ];

  it("列出短链与点击；有 analytics:link 时可新建（带 Idempotency-Key）与停用", async () => {
    serve(
      session(["analytics:link"]),
      { method: "POST", path: "/api/admin/v1/analytics/short-links/101/disable", body: { ...links[0], status: "DISABLED" } },
      { method: "POST", path: "/api/admin/v1/analytics/short-links", body: links[0] },
      { path: "/api/admin/v1/analytics/short-links", body: links },
    );
    renderPage(<ShortLinksPage />);
    const row = (await screen.findByText("aB12cd")).closest("tr")!;
    const disableButton = await within(row).findByRole("button", { name: /停\s*用/ });
    expect(within(row).getByText("12")).toBeTruthy();
    expect(within(row).getByText("3")).toBeTruthy();
    const disabledRow = screen.getByText("zz99yy").closest("tr")!;
    expect(within(disabledRow).queryByRole("button", { name: /停\s*用/ })).toBeNull();

    fireEvent.click(disableButton);
    fireEvent.click(await screen.findByRole("button", { name: /OK|确\s*定/ }));
    await waitFor(() => expect(calls.some((c) => c.method === "POST" && c.path.endsWith("/101/disable"))).toBe(true));

    fireEvent.click(screen.getByRole("button", { name: "新建短链" }));
    fireEvent.change(await screen.findByLabelText("目标地址（本站页面）"), { target: { value: "https://www.example.test/p/2" } });
    fireEvent.change(screen.getByLabelText("utm_source"), { target: { value: "tiktok" } });
    fireEvent.click(screen.getByRole("button", { name: /创\s*建/ }));
    await waitFor(() =>
      expect(calls.find((c) => c.method === "POST" && c.path === "/api/admin/v1/analytics/short-links")?.body).toMatchObject({
        targetUrl: "https://www.example.test/p/2",
        utmSource: "tiktok",
      }),
    );
  });

  it("只有 analytics:read 时只读", async () => {
    serve(session(["analytics:read"]), { path: "/api/admin/v1/analytics/short-links", body: links });
    renderPage(<ShortLinksPage />);
    await screen.findByText("aB12cd");
    await waitFor(() => expect(calls.some((c) => c.path === "/api/admin/v1/session")).toBe(true));
    expect(screen.queryByRole("button", { name: "新建短链" })).toBeNull();
    expect(screen.queryByRole("button", { name: /停\s*用/ })).toBeNull();
  });
});
