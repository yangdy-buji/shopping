import { QueryClient, QueryClientProvider } from "@tanstack/react-query";
import { cleanup, fireEvent, render, screen, waitFor, within } from "@testing-library/react";
import { App as AntApp } from "antd";
import { MemoryRouter, Route, Routes } from "react-router";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { calls, lastDialog, pick, renderPage, serve } from "../../test-utils";
import { CaseDetailPage, SidebarPanel } from "./CaseDetailPage";
import { CasesPage } from "./CasesPage";
import { CompensationsPage } from "./CompensationsPage";
import { errorText, money, slaState, time } from "./csApi";

const m = (amount: string) => ({ amount, currency: "USD" });
const now = Date.parse("2026-12-10T18:00:00Z");
const caseItem = {
  caseNo: "CS1",
  type: "INQUIRY",
  subType: "OTHER",
  subject: "Where is my order",
  status: "ASSIGNED",
  priority: "P3",
  channel: "WEB",
  orderNo: "S1",
  assigneeId: "101",
  slaResolveAt: new Date(Date.now() + 3 * 3600 * 1000).toISOString(),
  createdAt: "2026-12-10T10:00:00Z",
};
const comp = {
  compensationNo: "CP1",
  sourceType: "GOODWILL",
  sourceNo: "r1",
  type: "GOODWILL",
  bearer: "PLATFORM",
  caseNo: "CS1",
  userId: "42",
  amount: m("50.00"),
  payoutMethod: "COUPON",
  status: "PENDING_APPROVAL",
  approvalLevel: 2,
  createdBy: "101",
  createdAt: "2026-12-10T10:00:00Z",
};
const detail = {
  summary: caseItem,
  requesterType: "BUYER",
  requesterId: "42",
  sellerId: "1",
  legalHold: false,
  timeline: [
    { eventType: "CREATED", actorType: "BUYER", actorId: "42", visibleTo: "ALL", at: "2026-12-10T10:00:00Z" },
    { eventType: "NOTE", actorType: "AGENT", actorId: "101", content: "checking", visibleTo: "INTERNAL", at: "2026-12-10T11:00:00Z" },
  ],
  compensations: [comp],
  externalConversations: ["STUB:T1"],
  actions: ["ASSIGN", "TRANSFER", "NOTE", "REPLY", "WAIT_REQUESTER", "WAIT_INTERNAL", "RESOLVE", "COMPENSATE", "LINK_ORDER"],
  sidebar: {
    buyerId: "42",
    buyerEmailMasked: "j***@example.test",
    orderNo: "S1",
    orders: [
      {
        orderNo: "S1",
        status: "SHIPPED",
        statusText: "Shipped",
        payAmount: m("25.00"),
        receiverNameMasked: "J*** D***",
        receiverPhoneMasked: "***23",
        receiverState: "CA",
        receiverZip3: "941**",
        itemTitles: ["Mug"],
        packages: [{ packageNo: "PK1", carrierCode: "USPS", trackingNo: "9400", latestEvent: "Delivered", deliveredAt: "2026-12-09T10:00:00Z", deliveredZip3: "941**", signatureObtained: false, deliveryPhotoAvailable: true }],
      },
    ],
    aftersales: [{ aftersaleNo: "AS1", type: "RETURN", status: "APPROVED", applyAmount: m("5.00"), refundTotal: m("0.00") }],
    compensations: [],
    recentEvents: [],
    unavailable: ["PACKAGES"],
  },
};

beforeEach(() => {
  calls.length = 0;
});
afterEach(() => {
  cleanup();
  vi.unstubAllGlobals();
});

describe("客服工具函数", () => {
  it("时限、金额、时间与错误", () => {
    expect(slaState({ slaResolveAt: "2026-12-10T17:00:00Z" }, now).label).toBe("已超时");
    expect(slaState({ slaFirstResponseAt: "2026-12-10T19:00:00Z", slaResolveAt: "2026-12-12T00:00:00Z" }, now).label).toBe("即将超时");
    expect(slaState({ slaResolveAt: "2026-12-11T00:00:00Z" }, now).label).toBe("6 小时");
    expect(slaState({}, now).label).toBe("—");
    expect(money(undefined)).toBe("—");
    expect(money(m("1.00"))).toBe("$1.00");
    expect(time(undefined)).toBe("—");
    expect(errorText(new Error("x"), "fb")).toBe("fb");
  });
});

describe("客服队列", () => {
  it("列表与筛选", async () => {
    serve({ path: "/api/admin/v1/cs/cases", body: { items: [caseItem], total: 1, page: 1, size: 20 } });
    renderPage(<CasesPage />, "/cs/cases", { "/cs/cases/:caseNo": "detail" });
    expect(await screen.findByText("Where is my order")).toBeTruthy();
    expect(screen.getByText("处理中")).toBeTruthy();
    expect(screen.getByText("咨询")).toBeTruthy();
    expect(screen.getByText("网站")).toBeTruthy(); // 渠道走字典（UAT §6.2 第 9 条）
    await pick("时限", "已超时");
    fireEvent.change(screen.getByLabelText("关键字"), { target: { value: "S1" } });
    fireEvent.click(screen.getByText("只看我的"));
    fireEvent.click(screen.getByRole("button", { name: /^查\s*询$/ }));
    await waitFor(() => expect(calls.some((c) => c.path.includes("sla=BREACHED") && c.path.includes("mine=true") && c.path.includes("keyword=S1"))).toBe(true));
    fireEvent.click(await screen.findByText("CS1"));
    expect(await screen.findByText("detail")).toBeTruthy();
  });
});

describe("工单详情", () => {
  function serveDetail() {
    serve(
      { method: "POST", path: "/api/admin/v1/cs/cases/CS1/", status: 204 },
      { method: "POST", path: "/api/admin/v1/cs/compensations", body: { no: "CP2" } },
      { path: "/api/admin/v1/cs/cases/CS1", body: detail },
    );
  }

  it("回复、结案、转派、关联与发起赔付", async () => {
    serveDetail();
    renderDetail();
    expect(await screen.findByText("工单 CS1")).toBeTruthy();
    expect(screen.getByText("checking")).toBeTruthy();
    // 时间线事件与操作方、请求方走字典，不显示 CREATED / AGENT 等内部码
    expect(screen.getByText("创建")).toBeTruthy();
    expect(screen.getAllByText("内部备注").length).toBeGreaterThan(1); // 时间线事件 + 备注单选
    expect(screen.getByText(/· 客服 101/)).toBeTruthy();
    expect(screen.queryByText("CREATED")).toBeNull();
    expect(screen.getByText(/J\*\*\* D\*\*\*/)).toBeTruthy();
    expect(screen.getByText(/暂不可用：PACKAGES/)).toBeTruthy();
    expect(screen.getByText(/包裹 PK1/)).toBeTruthy();
    expect(screen.getByText(/AS1 · RETURN/)).toBeTruthy();

    fireEvent.click(screen.getByRole("button", { name: /^认\s*领$/ }));
    await waitFor(() => expect(calls.some((c) => c.path.endsWith("/assign"))).toBe(true));
    fireEvent.click(screen.getByRole("button", { name: "等待买家" }));
    await waitFor(() => expect(calls.some((c) => c.path.endsWith("/status") && (c.body as { target: string }).target === "WAIT_REQUESTER")).toBe(true));
    fireEvent.click(screen.getByRole("button", { name: "等待内部" }));
    await waitFor(() => expect(calls.some((c) => (c.body as { target?: string })?.target === "WAIT_INTERNAL")).toBe(true));

    fireEvent.click(screen.getByLabelText("回复买家（邮件提醒）"));
    fireEvent.change(screen.getByLabelText("内容"), { target: { value: "We shipped it" } });
    fireEvent.click(screen.getByRole("button", { name: /^提\s*交$/ }));
    await waitFor(() => expect(calls.some((c) => c.path.endsWith("/notes") && (c.body as { visibleTo: string }).visibleTo === "REQUESTER")).toBe(true));

    fireEvent.click(screen.getByRole("button", { name: /^结\s*案$/ }));
    let dialog = await lastDialog();
    fireEvent.change(within(dialog).getByLabelText("摘要"), { target: { value: "done" } });
    fireEvent.click(within(dialog).getByRole("button", { name: /OK|确/ }));
    await waitFor(() => expect(calls.some((c) => c.path.endsWith("/resolve") && (c.body as { resolutionCode: string }).resolutionCode === "ANSWERED")).toBe(true));

    fireEvent.click(screen.getByRole("button", { name: /^转\s*派$/ }));
    dialog = await lastDialog();
    fireEvent.change(within(dialog).getByLabelText("原因"), { target: { value: "refund" } });
    fireEvent.click(within(dialog).getByRole("button", { name: /OK|确/ }));
    await waitFor(() => expect(calls.some((c) => c.path.endsWith("/transfer"))).toBe(true));

    fireEvent.click(screen.getByRole("button", { name: "关联订单" }));
    dialog = await lastDialog();
    fireEvent.change(within(dialog).getByLabelText("子单号"), { target: { value: "S2" } });
    fireEvent.click(within(dialog).getByRole("button", { name: /OK|确/ }));
    await waitFor(() => expect(calls.some((c) => c.path.endsWith("/link") && (c.body as { orderNo: string }).orderNo === "S2")).toBe(true));

    fireEvent.click(screen.getByRole("button", { name: "发起赔付" }));
    dialog = await lastDialog();
    fireEvent.change(within(dialog).getByLabelText("金额"), { target: { value: "15.00" } });
    fireEvent.change(within(dialog).getByLabelText("原因"), { target: { value: "late" } });
    fireEvent.click(within(dialog).getByRole("button", { name: /OK|确/ }));
    await waitFor(() => {
      const c = calls.find((x) => x.method === "POST" && x.path === "/api/admin/v1/cs/compensations");
      expect(c?.body).toMatchObject({ caseNo: "CS1", type: "GOODWILL", bearer: "PLATFORM", amount: m("15.00"), payoutMethod: "COUPON", reason: "late" });
      expect((c?.body as { requestId: string }).requestId).toBeTruthy();
    });
  });

  it("结案后只显示重开与关闭；接口失败提示", async () => {
    serve(
      { method: "POST", path: "/api/admin/v1/cs/cases/CS1/reopen", status: 409, body: { code: "CS_WINDOW_CLOSED", message: "Too late" } },
      { path: "/api/admin/v1/cs/cases/CS1", body: { ...detail, summary: { ...caseItem, status: "RESOLVED" }, resolutionCode: "ANSWERED", actions: ["NOTE", "CLOSE", "REOPEN"], compensations: [] } },
    );
    renderDetail();
    expect(await screen.findByText("已解答")).toBeTruthy();
    expect(screen.queryByRole("button", { name: /^认\s*领$/ })).toBeNull();
    expect(screen.getAllByText("暂无赔付").length).toBeGreaterThan(0);
    fireEvent.click(screen.getByRole("button", { name: /^重\s*开$/ }));
    expect(await screen.findByText("Too late")).toBeTruthy();
  });

  it("工单不存在", async () => {
    serve();
    renderDetail();
    expect(await screen.findByText("Not found")).toBeTruthy();
  });

  it("侧栏无数据", () => {
    renderPage(<SidebarPanel />);
    expect(screen.getByText("无数据")).toBeTruthy();
  });
});

function renderDetail() {
  const client = new QueryClient({ defaultOptions: { queries: { retry: false } } });
  return render(
    <QueryClientProvider client={client}>
      <AntApp>
        <MemoryRouter initialEntries={["/cs/cases/CS1"]}>
          <Routes>
            <Route path="/cs/cases/:caseNo" element={<CaseDetailPage />} />
          </Routes>
        </MemoryRouter>
      </AntApp>
    </QueryClientProvider>,
  );
}

describe("赔付单", () => {
  it("审批、驳回与登记打款", async () => {
    serve(
      { path: "/api/admin/v1/session", body: { staffId: "1", permissions: ["*"] } },
      { method: "POST", path: "/api/admin/v1/cs/compensations/", status: 204 },
      { path: "/api/admin/v1/cs/compensation-rules", body: [{ type: "GOODWILL", level: 1, maxAmount: m("20.00"), approverRole: "CS_AGENT" }] },
      {
        path: "/api/admin/v1/cs/compensations",
        body: {
          items: [comp, { ...comp, compensationNo: "CP3", status: "PENDING_PAYOUT", payoutMethod: "MANUAL_PAYOUT", approvedBy: "102", secondApprovedBy: "103" }],
          total: 2,
          page: 1,
          size: 20,
        },
      },
    );
    renderPage(<CompensationsPage />);
    expect(await screen.findByText("CP1")).toBeTruthy();
    expect(await screen.findByText(/第 1 级：≤ \$20.00/)).toBeTruthy();
    expect(screen.getByText("发起 101 / 审批 102 / 复核 103")).toBeTruthy();
    fireEvent.click(screen.getByRole("button", { name: /^通\s*过$/ }));
    await waitFor(() => expect(calls.some((c) => c.path.endsWith("/CP1/approve") && (c.body as { approved: boolean }).approved)).toBe(true));
    fireEvent.click(screen.getByRole("button", { name: /^驳\s*回$/ }));
    await waitFor(() => expect(calls.some((c) => c.path.endsWith("/CP1/approve") && !(c.body as { approved: boolean }).approved)).toBe(true));
    fireEvent.click(screen.getByRole("button", { name: "登记打款" }));
    const dialog = await lastDialog();
    fireEvent.change(within(dialog).getByLabelText("打款凭证号"), { target: { value: "WIRE-1" } });
    fireEvent.click(within(dialog).getByRole("button", { name: /OK|确/ }));
    await waitFor(() => expect(calls.some((c) => c.path.endsWith("/CP3/payout") && (c.body as { payoutRef: string }).payoutRef === "WIRE-1")).toBe(true));
    await pick("来源", "售后裁决");
    fireEvent.click(screen.getByRole("button", { name: /^查\s*询$/ }));
    await waitFor(() => expect(calls.some((c) => c.path.includes("sourceType=AFTERSALE_ARBITRATION"))).toBe(true));
  });

  it("已打款的显示凭证号（走查 FC-6，变更 5-#795）", async () => {
    serve(
      { path: "/api/admin/v1/session", body: { staffId: "5", permissions: ["cs:compensation"] } },
      { path: "/api/admin/v1/cs/compensation-rules", body: [] },
      {
        path: "/api/admin/v1/cs/compensations",
        body: { items: [{ ...comp, compensationNo: "CP9", status: "PAID", payoutMethod: "MANUAL_PAYOUT", payoutRef: "WALK-F9-0001" }], total: 1, page: 1, size: 20 },
      },
    );
    renderPage(<CompensationsPage />);
    expect(await screen.findByText("CP9")).toBeTruthy();
    expect(screen.getByRole("columnheader", { name: "打款凭证" })).toBeTruthy();
    expect(screen.getByText("WALK-F9-0001")).toBeTruthy();
  });

  it("没有审批与打款权限：不显示按钮（变更 iteration-5 #322）", async () => {
    serve(
      { path: "/api/admin/v1/session", body: { staffId: "4", permissions: ["cs:compensation"] } },
      { path: "/api/admin/v1/cs/compensation-rules", body: [] },
      { path: "/api/admin/v1/cs/compensations", body: { items: [comp], total: 1, page: 1, size: 20 } },
    );
    renderPage(<CompensationsPage />);
    expect(await screen.findByText("CP1")).toBeTruthy();
    expect(screen.queryByRole("button", { name: /^通\s*过$/ })).toBeNull();
    expect(screen.queryByRole("button", { name: /^驳\s*回$/ })).toBeNull();
  });

  it("审批失败提示", async () => {
    serve(
      { path: "/api/admin/v1/session", body: { staffId: "1", permissions: ["*"] } },
      { method: "POST", path: "/api/admin/v1/cs/compensations/CP1/approve", status: 403, body: { code: "CS_COMPENSATION_APPROVER_INVALID", message: "You can't approve this compensation." } },
      { path: "/api/admin/v1/cs/compensation-rules", body: [] },
      { path: "/api/admin/v1/cs/compensations", body: { items: [comp], total: 1, page: 1, size: 20 } },
    );
    renderPage(<CompensationsPage />);
    fireEvent.click(await screen.findByRole("button", { name: /^通\s*过$/ }));
    expect(await screen.findByText("You can't approve this compensation.")).toBeTruthy();
  });
});
