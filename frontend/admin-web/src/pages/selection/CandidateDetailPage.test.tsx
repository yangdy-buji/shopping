import { QueryClient, QueryClientProvider } from "@tanstack/react-query";
import { cleanup, fireEvent, render, screen, waitFor, within } from "@testing-library/react";
import { App as AntApp } from "antd";
import { MemoryRouter, Route, Routes } from "react-router";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { calls, lastDialog, serve } from "../../test-utils";
import { CandidateDetailPage } from "./CandidateDetailPage";

const usd = (amount: string) => ({ amount, currency: "USD" });
const BASE = "/api/admin/v1/selection";

const latest = {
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
  dimensions: [],
  reportStatus: "GENERATED",
  reportStatusKey: null,
  outlook: "STRONG",
  aiRecommendation: "LIST",
  notes: [],
};

const report = {
  outlook: "PROMISING",
  outlookSummary: "需求稳定上升。",
  trend: { stage: "EMERGING", seasonality: "none" },
  price: { low: 39, high: 69, recommended: 49.99, rationale: "mid", competitorPrices: [] },
  expectation: { sales30dLow: 10, sales30dHigh: 40, conversionLow: 0.01, conversionHigh: 0.03 },
  risks: [{ type: "LOGISTICS", description: "体积较大。", severity: "MEDIUM" }],
  recommendation: { action: "LIST", reason: "毛利充足。" },
  citations: [
    { url: "https://shop.example.com/desk", excerpt: "Desk $59" },
    { url: "javascript:alert(1)", excerpt: "bad" },
  ],
};

const workspace = (over: Record<string, unknown> = {}, previewOver: Record<string, unknown> = {}) => ({
  detail: {
    candidateId: "9001",
    topicId: "501",
    topicName: "standing desk",
    status: "PASSED",
    lastBizDate: "2026-11-19",
    filterHits: [],
    notes: ["SELECTION_NOTE.NO_BRAND_DECLARE"],
    costDetailJson: JSON.stringify({ paymentFee: "1.75", returnReserve: "1.00", cac: "0.35", stock: "120", shippingOption: "USPS", params: { marginFloor: "0.25" } }),
    latest,
    reportJson: JSON.stringify(report),
    verificationJson: null,
  },
  evidence: [
    { sourceCode: "youtube", bizDate: "2026-11-19", subject: "standing desk", metricType: "VIEWS", strength: 0.9, evidenceUrls: ["https://youtube.example.com/v1", "http://insecure.example.com"] },
  ],
  siblings: [],
  preview: {
    content: {
      title: "Adjustable Standing Desk",
      features: ["Height adjustable", "Steel frame", "Easy assembly"],
      description: "A sturdy desk.",
      imageUrls: ["https://img.example.com/a.jpg"],
      categoryId: "1203",
      brand: "Generic",
      attributes: { color: "black" },
      complianceConfirmed: false,
    },
    draftSource: "SOURCE",
    draftOutcome: "OK",
    complianceFlags: [],
    categoryPath: "Home > Office > Desks",
    sourceImages: ["https://img.example.com/a.jpg", "https://img.example.com/b.jpg"],
    price: usd("49.99"),
    stockCap: 20,
    maxStockCap: 50,
    deliveryMinDays: 3,
    deliveryMaxDays: 6,
    ...previewOver,
  },
  lastDecision: null,
  listing: null,
  decidable: true,
  listingEnabled: true,
  gatewayEnabled: true,
  ...over,
});

const check = (amount: string, marginRate: number, meetsFloor = true) => ({
  price: usd(amount),
  sourceCost: usd("20.00"),
  shipping: usd("5.00"),
  paymentFee: usd("1.00"),
  returnReserve: usd("0.50"),
  cac: usd("0.35"),
  landedCost: usd("26.85"),
  marginAmount: usd("-1.85"),
  marginRate,
  marginFloor: 0.25,
  meetsFloor,
});

const session = (permissions: string[]) => ({ path: "/api/admin/v1/session", body: { staffId: "2", displayName: "Ops", permissions } });

function renderDetail(...routes: Parameters<typeof serve>) {
  serve(...routes);
  const client = new QueryClient({ defaultOptions: { queries: { retry: false } } });
  return render(
    <QueryClientProvider client={client}>
      <AntApp>
        <MemoryRouter initialEntries={["/selection/candidates/9001"]}>
          <Routes>
            <Route path="/selection/candidates/:candidateId" element={<CandidateDetailPage />} />
          </Routes>
        </MemoryRouter>
      </AntApp>
    </QueryClientProvider>,
  );
}

const decisionResult = { decision: { decisionId: "8001", candidateId: "9001", decision: "REJECT", reasonCode: "LOW_MARGIN", decidedBy: "2", decidedAt: "2026-11-19T12:00:00Z" }, listing: null };

describe("候选详情", () => {
  beforeEach(() => {
    calls.length = 0;
  });
  afterEach(() => {
    cleanup();
    vi.unstubAllGlobals();
  });

  it("没有类目查看权限（403）时退回类目 id 输入框，页面不报错；能读到类目树时用树选择", async () => {
    renderDetail(
      session(["selection:read", "selection:manage"]),
      { path: "/api/admin/v1/catalog/categories", status: 403, body: { code: "COMMON_FORBIDDEN", message: "forbidden" } },
      { method: "POST", path: `${BASE}/candidates/9001/price-check`, body: check("49.99", 0.4379) },
      { path: `${BASE}/candidates/9001`, body: workspace() },
    );
    await screen.findByDisplayValue("Adjustable Standing Desk");
    expect(((await screen.findByLabelText("类目 id")) as HTMLInputElement).value).toBe("1203");
    expect(screen.queryByRole("alert")).toBeNull();
    cleanup();
    renderDetail(
      session(["*"]),
      { path: "/api/admin/v1/catalog/categories", body: [{ categoryId: "1", name: "Office", leaf: false, children: [{ categoryId: "1203", name: "Desks", leaf: true, children: [] }] }] },
      { method: "POST", path: `${BASE}/candidates/9001/price-check`, body: check("49.99", 0.4379) },
      { path: `${BASE}/candidates/9001`, body: workspace() },
    );
    await screen.findByDisplayValue("Adjustable Standing Desk");
    expect(await screen.findByText("Desks")).toBeTruthy();
    expect(screen.queryByLabelText("类目 id")).toBeNull();
  });

  it("改售价后防抖调用 price-check，显示返回的毛利率与是否达到底线", async () => {
    renderDetail(
      session(["selection:read", "selection:manage"]),
      { method: "POST", path: `${BASE}/candidates/9001/price-check`, body: check("49.99", 0.4379) },
      { path: `${BASE}/candidates/9001`, body: workspace() },
    );
    expect(await screen.findByDisplayValue("Adjustable Standing Desk")).toBeTruthy();
    // 初值也走服务端试算
    await waitFor(() => expect(screen.getByTestId("price-check-margin-rate").textContent).toBe("43.8%"));
    // 换一个响应：25.00 的试算
    serve(
      session(["selection:read", "selection:manage"]),
      { method: "POST", path: `${BASE}/candidates/9001/price-check`, body: check("25.00", -0.074, false) },
      { path: `${BASE}/candidates/9001`, body: workspace() },
    );
    const before = calls.length;
    fireEvent.change(screen.getByLabelText("售价"), { target: { value: "25" } });
    await waitFor(() => expect(screen.getByTestId("price-check-margin-rate").textContent).toBe("-7.4%"));
    expect(screen.getByText("低于底线")).toBeTruthy();
    const req = calls.filter((c) => c.path === `${BASE}/candidates/9001/price-check`).at(-1);
    expect(req?.body).toEqual({ price: { amount: "25.00", currency: "USD" } });
    expect(calls.slice(before).filter((c) => c.path.endsWith("/price-check"))).toHaveLength(1);
  });

  it("驳回不选原因不能提交；选原因后提交 body 含 reasonCode", async () => {
    renderDetail(
      session(["selection:read", "selection:manage"]),
      { method: "POST", path: `${BASE}/candidates/9001/price-check`, body: check("49.99", 0.4379) },
      { method: "POST", path: `${BASE}/candidates/9001/decision`, body: decisionResult },
      { path: `${BASE}/candidates/9001`, body: workspace() },
    );
    await screen.findByDisplayValue("Adjustable Standing Desk");
    const rejectBtn = await screen.findByRole("button", { name: /驳\s*回/ });
    fireEvent.click(rejectBtn);
    const dialog = await lastDialog();
    const ok = within(dialog).getByRole("button", { name: /驳\s*回/ });
    expect(ok.hasAttribute("disabled")).toBe(true);
    fireEvent.click(ok);
    expect(calls.some((c) => c.method === "POST" && c.path.endsWith("/decision"))).toBe(false);
    // 选「其他」须填说明
    fireEvent.click(within(dialog).getByLabelText("其他"));
    await waitFor(() => expect(ok.hasAttribute("disabled")).toBe(false));
    fireEvent.click(ok);
    expect(await within(dialog).findByText("选「其他」时须填写说明")).toBeTruthy();
    expect(calls.some((c) => c.method === "POST" && c.path.endsWith("/decision"))).toBe(false);
    fireEvent.click(within(dialog).getByLabelText("利润低"));
    fireEvent.click(ok);
    await waitFor(() =>
      expect(calls.find((c) => c.method === "POST" && c.path === `${BASE}/candidates/9001/decision`)?.body).toMatchObject({
        decision: "REJECT",
        reasonCode: "LOW_MARGIN",
      }),
    );
  });

  it("listingEnabled=false 时「通过并上架」禁用并提示，观察仍可用", async () => {
    renderDetail(
      session(["selection:read", "selection:manage"]),
      { method: "POST", path: `${BASE}/candidates/9001/price-check`, body: check("49.99", 0.4379) },
      { path: `${BASE}/candidates/9001`, body: workspace({ listingEnabled: false }) },
    );
    await screen.findByDisplayValue("Adjustable Standing Desk");
    const list = await screen.findByRole("button", { name: "通过并上架" });
    expect(list.hasAttribute("disabled")).toBe(true);
    expect(screen.getAllByText("一键上架未开启，只能观察 / 驳回").length).toBeGreaterThan(0);
    expect(screen.getByRole("button", { name: /观\s*察/ }).hasAttribute("disabled")).toBe(false);
  });

  it("动作网关关闭时「通过并上架」置灰并提示（AGW，不绕过网关）", async () => {
    renderDetail(
      session(["selection:read", "selection:manage"]),
      { method: "POST", path: `${BASE}/candidates/9001/price-check`, body: check("49.99", 0.4379) },
      { path: `${BASE}/candidates/9001`, body: workspace({ gatewayEnabled: false }) },
    );
    await screen.findByDisplayValue("Adjustable Standing Desk");
    const list = await screen.findByRole("button", { name: "通过并上架" });
    expect(list.hasAttribute("disabled")).toBe(true);
    expect(screen.getAllByText("动作网关未开启，「通过并上架」暂不可用").length).toBeGreaterThan(0);
  });

  it("已提交到「待我处理」时提示并链接到收件箱（AGW）", async () => {
    renderDetail(
      session(["selection:read", "selection:manage"]),
      { method: "POST", path: `${BASE}/candidates/9001/price-check`, body: check("49.99", 0.4379) },
      { path: `${BASE}/candidates/9001`, body: workspace({ decidable: false, pendingInboxItemId: "77" }) },
    );
    await screen.findByDisplayValue("Adjustable Standing Desk");
    expect(screen.getAllByText("已提交到「待我处理」，等待批准").length).toBeGreaterThan(0);
    expect(screen.getByRole("link", { name: "去处理" }).getAttribute("href")).toBe("/agent/inbox");
    expect((await screen.findByRole("button", { name: "通过并上架" })).hasAttribute("disabled")).toBe(true);
  });

  it("通过并上架提交内容、售价、库存上限；类目要求合规申报时须先勾选确认", async () => {
    renderDetail(
      session(["*"]),
      { method: "POST", path: `${BASE}/candidates/9001/price-check`, body: check("49.99", 0.4379) },
      { method: "POST", path: `${BASE}/candidates/9001/decision`, body: { ...decisionResult, decision: { ...decisionResult.decision, decision: "LIST" } } },
      { path: `${BASE}/candidates/9001`, body: workspace({}, { complianceFlags: ["PROP65", "BATTERIES"] }) },
    );
    await screen.findByDisplayValue("Adjustable Standing Desk");
    const list = await screen.findByRole("button", { name: "通过并上架" });
    expect(list.hasAttribute("disabled")).toBe(true);
    fireEvent.click(screen.getByLabelText(/我确认：无需 Prop 65 警示/));
    await waitFor(() => expect(list.hasAttribute("disabled")).toBe(false));
    fireEvent.click(list);
    await waitFor(() =>
      expect(calls.find((c) => c.method === "POST" && c.path.endsWith("/decision"))?.body).toEqual({
        decision: "LIST",
        content: {
          title: "Adjustable Standing Desk",
          features: ["Height adjustable", "Steel frame", "Easy assembly"],
          description: "A sturdy desk.",
          imageUrls: ["https://img.example.com/a.jpg"],
          categoryId: "1203",
          brand: "Generic",
          attributes: { color: "black" },
          complianceConfirmed: true,
        },
        price: { amount: "49.99", currency: "USD" },
        stockCap: 20,
      }),
    );
  });

  it("显示证据（只放 https）、成本拆解、AI 报告与提示；只读权限不显示写按钮", async () => {
    renderDetail(
      session(["selection:read"]),
      { method: "POST", path: `${BASE}/candidates/9001/price-check`, body: check("49.99", 0.4379) },
      { path: `${BASE}/candidates/9001`, body: workspace() },
    );
    await screen.findByDisplayValue("Adjustable Standing Desk");
    const link = screen.getByText("https://youtube.example.com/v1").closest("a")!;
    expect(link.getAttribute("target")).toBe("_blank");
    expect(link.getAttribute("rel")).toContain("noopener");
    expect(screen.queryByText("http://insecure.example.com")).toBeNull();
    expect(screen.getByText("$1.75")).toBeTruthy();
    expect(screen.getByText("需求稳定上升。")).toBeTruthy();
    expect(screen.getByText("https://shop.example.com/desk")).toBeTruthy();
    expect(screen.queryByText("javascript:alert(1)")).toBeNull();
    expect(screen.getByText("无品牌：上架时按无标识申报")).toBeTruthy();
    expect(screen.getByText("3–6 天")).toBeTruthy();
    await waitFor(() => expect(calls.some((c) => c.path === "/api/admin/v1/session")).toBe(true));
    expect(screen.queryByRole("button", { name: "通过并上架" })).toBeNull();
    expect(screen.queryByRole("button", { name: /驳\s*回/ })).toBeNull();
  });

  it("上架失败时显示七步进度与原因，「修改文案后重试」带上预览内容", async () => {
    const listing = {
      decisionId: "8001",
      candidateId: "9001",
      title: "Adjustable Standing Desk",
      price: usd("49.99"),
      stockCap: 20,
      status: "FAILED",
      currentStep: "LISTING_SUBMIT",
      lastError: "SEL_LISTING_CONTENT_BLOCKED",
      createdBy: "2",
      createdAt: "2026-11-19T12:00:00Z",
      steps: [
        { step: "SOURCE_APPROVE", seq: 1, status: "SUCCEEDED", attempt: 1 },
        { step: "ASSET_REGISTER", seq: 2, status: "SUCCEEDED", attempt: 1 },
        { step: "LISTING_SUBMIT", seq: 3, status: "FAILED", attempt: 2, errorKind: "BUSINESS", lastError: "SEL_LISTING_CONTENT_BLOCKED" },
      ],
    };
    renderDetail(
      session(["selection:read", "selection:manage"]),
      { method: "POST", path: `${BASE}/candidates/9001/price-check`, body: check("49.99", 0.4379) },
      { method: "POST", path: `${BASE}/listings/8001/retry`, body: { ...listing, status: "RUNNING" } },
      { path: `${BASE}/listings/8001/flow`, body: listing },
      { path: `${BASE}/candidates/9001`, body: workspace({ listing, decidable: false }) },
    );
    await screen.findByDisplayValue("Adjustable Standing Desk");
    const row = screen.getAllByText("发品提交").map((n) => n.closest<HTMLElement>("tr.ant-table-row")).find(Boolean)!;
    expect(within(row).getByText("失败")).toBeTruthy();
    expect(within(row).getByText("等人处理")).toBeTruthy();
    expect(screen.getAllByText("上架文案命中内容红线，请修改后重试。").length).toBeGreaterThan(0);
    expect(screen.getByText("设价").closest("tr.ant-table-row")!.textContent).toContain("未开始");
    fireEvent.change(screen.getByDisplayValue("Adjustable Standing Desk"), { target: { value: "Standing Desk" } });
    fireEvent.click(await screen.findByRole("button", { name: "修改文案后重试" }));
    await waitFor(() => {
      const body = calls.find((c) => c.method === "POST" && c.path === `${BASE}/listings/8001/retry`)?.body as { content: { title: string; complianceConfirmed: boolean } };
      expect(body?.content).toMatchObject({ title: "Standing Desk", complianceConfirmed: false });
    });
  });
});
