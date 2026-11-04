import { QueryClient, QueryClientProvider } from "@tanstack/react-query";
import { cleanup, fireEvent, render, screen, waitFor, within } from "@testing-library/react";
import { App as AntApp } from "antd";
import { MemoryRouter, Route, Routes } from "react-router";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { calls, lastDialog, renderPage, serve } from "../../test-utils";
import { CaseDetailPage } from "./CaseDetailPage";
import { ComplaintsPage } from "./CasesPage";

/** 迭代 5 切片 5D：投诉判定、举报 / 侵权通知处置（按后端 actions 显示按钮）与“投诉与举报”队列。 */
const base = {
  requesterId: "42",
  sellerId: "1",
  legalHold: false,
  timeline: [],
  compensations: [],
  externalConversations: [],
  sidebar: { orders: [], aftersales: [], compensations: [], recentEvents: [], unavailable: [] },
};
const complaintCase = {
  ...base,
  summary: { caseNo: "CS1", type: "COMPLAINT", subType: "COUNTERFEIT", subject: "Complaint", status: "NEW", priority: "P2", channel: "WEB" },
  requesterType: "BUYER",
  offerId: "7001",
  complaint: { target: "OFFER", offerId: "7001", reasonCode: "COUNTERFEIT", description: "Fake logo", evidenceUrls: ["https://s3/e1"], dispositions: [] },
  actions: ["ASSIGN", "NOTE", "RESOLVE", "COMPENSATE", "RULE"],
};
const noticeCase = (stage: string, actions: string[], extra: Record<string, unknown> = {}) => ({
  ...base,
  summary: { caseNo: "CS2", type: "IP_NOTICE", subType: "COPYRIGHT", subject: "Copyright notice", status: "NEW", priority: "P2", channel: "WEB" },
  requesterType: "RIGHTS_HOLDER",
  requesterId: "0",
  legalHold: true,
  notice: {
    kind: "COPYRIGHT",
    offerIds: ["7001"],
    takenDownOfferIds: [],
    workDescription: "My photos",
    infringingUrls: ["https://shop.test/p/a"],
    goodFaithStatement: true,
    accuracyStatement: true,
    signature: "Ann",
    completeness: "COMPLETE",
    stage,
    rightsHolderAction: false,
    ...extra,
  },
  actions,
});

beforeEach(() => {
  calls.length = 0;
});
afterEach(() => {
  cleanup();
  vi.unstubAllGlobals();
});

function renderDetail(caseNo: string) {
  const client = new QueryClient({ defaultOptions: { queries: { retry: false } } });
  return render(
    <QueryClientProvider client={client}>
      <AntApp>
        <MemoryRouter initialEntries={[`/cs/cases/${caseNo}`]}>
          <Routes>
            <Route path="/cs/cases/:caseNo" element={<CaseDetailPage />} />
          </Routes>
        </MemoryRouter>
      </AntApp>
    </QueryClientProvider>,
  );
}

describe("投诉与举报队列", () => {
  it("默认只查投诉、举报与侵权通知", async () => {
    serve({ path: "/api/admin/v1/cs/cases", body: { items: [], total: 0, page: 1, size: 20 } });
    renderPage(<ComplaintsPage />, "/cs/complaints");
    expect(await screen.findByText("投诉与举报")).toBeTruthy();
    await waitFor(() => expect(calls.some((c) => c.path.includes("types=COMPLAINT%2CREPORT%2CIP_NOTICE") || c.path.includes("types=COMPLAINT,REPORT,IP_NOTICE"))).toBe(true));
  });
});

describe("投诉判定", () => {
  it("支持投诉方：下架商品并附带赔付", async () => {
    serve(
      { method: "POST", path: "/api/admin/v1/cs/cases/CS1/ruling", status: 204 },
      { path: "/api/admin/v1/cs/cases/CS1", body: complaintCase },
    );
    renderDetail("CS1");
    expect(await screen.findByText("Fake logo")).toBeTruthy();
    expect(screen.getByText("仿冒")).toBeTruthy();
    fireEvent.click(screen.getByRole("button", { name: /^判\s*定$/ }));
    const dialog = await lastDialog();
    fireEvent.change(within(dialog).getByLabelText("判定理由"), { target: { value: "Confirmed counterfeit" } });
    fireEvent.click(within(dialog).getByText("下架商品 7001"));
    fireEvent.click(within(dialog).getByText(/附带赔付/));
    fireEvent.change(await within(dialog).findByLabelText("赔付金额"), { target: { value: "30.00" } });
    fireEvent.click(within(dialog).getByRole("button", { name: /OK|确/ }));
    await waitFor(() => {
      const c = calls.find((x) => x.method === "POST" && x.path.endsWith("/CS1/ruling"));
      expect(c?.body).toMatchObject({
        ruling: "SUPPORT_COMPLAINANT",
        reason: "Confirmed counterfeit",
        takedownOfferIds: ["7001"],
        compensation: { type: "OTHER", bearer: "PLATFORM", amount: { amount: "30.00", currency: "USD" }, payoutMethod: "COUPON" },
      });
      expect((c?.body as { requestId: string }).requestId).toBeTruthy();
    });
  });

  it("已裁决的投诉显示结论、不再显示判定", async () => {
    serve({
      path: "/api/admin/v1/cs/cases/CS1",
      body: {
        ...complaintCase,
        resolutionCode: "TAKEN_DOWN",
        complaint: { ...complaintCase.complaint, ruling: "SUPPORT_COMPLAINANT", rulingReason: "Removed", dispositions: ["TAKEDOWN:7001"] },
        actions: ["NOTE", "REOPEN"],
      },
    });
    renderDetail("CS1");
    expect(await screen.findByText("TAKEDOWN:7001")).toBeTruthy();
    expect(screen.getByText("已下架")).toBeTruthy();
    expect(screen.queryByRole("button", { name: /^判\s*定$/ })).toBeNull();
  });
});

describe("侵权通知处置", () => {
  it("判定完整与下架", async () => {
    serve(
      { method: "POST", path: "/api/admin/v1/cs/cases/CS2/notice/", status: 204 },
      { path: "/api/admin/v1/cs/cases/CS2", body: noticeCase("RECEIVED", ["NOTE", "REVIEW_NOTICE", "TAKEDOWN"]) },
    );
    renderDetail("CS2");
    expect(await screen.findByText("版权（DMCA）")).toBeTruthy();
    expect(screen.getByText("法律保留")).toBeTruthy();
    fireEvent.click(screen.getByRole("button", { name: "判定完整 / 属实" }));
    await waitFor(() => expect(calls.some((c) => c.path.endsWith("/notice/review") && (c.body as { complete: boolean }).complete)).toBe(true));
    fireEvent.click(screen.getByRole("button", { name: /^下\s*架$/ }));
    const dialog = await lastDialog();
    expect((within(dialog).getByLabelText("商品 ID") as HTMLTextAreaElement).value).toBe("7001");
    fireEvent.click(within(dialog).getByRole("button", { name: /OK|确/ }));
    await waitFor(() => expect(calls.some((c) => c.path.endsWith("/notice/takedown") && (c.body as { offerIds: string[] }).offerIds[0] === "7001")).toBe(true));
  });

  it("只给链接的通知：法务填写商品 ID 后下架", async () => {
    serve(
      { method: "POST", path: "/api/admin/v1/cs/cases/CS2/notice/", status: 204 },
      { path: "/api/admin/v1/cs/cases/CS2", body: noticeCase("RECEIVED", ["NOTE", "TAKEDOWN"], { offerIds: [] }) },
    );
    renderDetail("CS2");
    fireEvent.click(await screen.findByRole("button", { name: /^下\s*架$/ }));
    const dialog = await lastDialog();
    expect(within(dialog).getByText("https://shop.test/p/a")).toBeTruthy();
    const ok = within(dialog).getByRole("button", { name: /OK|确/ }) as HTMLButtonElement;
    expect(ok.disabled).toBe(true);
    fireEvent.change(within(dialog).getByLabelText("商品 ID"), { target: { value: "abc" } });
    expect(within(dialog).getByText("只能填写数字 ID")).toBeTruthy();
    fireEvent.change(within(dialog).getByLabelText("商品 ID"), { target: { value: "7002, 7003" } });
    fireEvent.click(ok);
    await waitFor(() => {
      const c = calls.find((x) => x.path.endsWith("/notice/takedown"));
      expect((c?.body as { offerIds: string[] }).offerIds).toEqual(["7002", "7003"]);
    });
  });

  it("登记反通知、权利人起诉、维持下架与查看反通知方联系方式", async () => {
    serve(
      { method: "POST", path: "/api/admin/v1/cs/cases/CS2/notice/counter-contact/reveal", body: { name: "Bob", email: "bob@example.test", phone: "1", address: "a" } },
      { method: "POST", path: "/api/admin/v1/cs/cases/CS2/notice/", status: 204 },
      {
        path: "/api/admin/v1/cs/cases/CS2",
        body: noticeCase("WAITING_PERIOD", ["NOTE", "COUNTER_NOTICE", "UPHOLD", "RIGHTS_HOLDER_ACTION"], {
          counterNotice: { statement: "mistake", materialLocation: "https://shop.test/p/a", consentToJurisdiction: true, signature: "Bob" },
          restoreDueAt: "2026-12-24T18:00:00Z",
        }),
      },
    );
    renderDetail("CS2");
    expect(await screen.findByText("反通知等待期")).toBeTruthy();
    expect(screen.queryByRole("button", { name: /^恢\s*复$/ })).toBeNull();

    fireEvent.click(screen.getByRole("button", { name: "登记反通知" }));
    let dialog = await lastDialog();
    for (const [label, value] of [
      ["声明", "mistake"],
      ["材料位置", "https://shop.test/p/a"],
      ["姓名", "Bob"],
      ["邮箱", "bob@example.test"],
      ["电话", "1"],
      ["地址", "a"],
      ["签名", "Bob"],
    ]) {
      fireEvent.change(within(dialog).getByLabelText(label), { target: { value } });
    }
    fireEvent.click(within(dialog).getByText(/同意联邦地区法院管辖/));
    fireEvent.click(within(dialog).getByRole("button", { name: /OK|确/ }));
    await waitFor(() => {
      const c = calls.find((x) => x.path.endsWith("/notice/counter"));
      expect(c?.body).toMatchObject({ statement: "mistake", contactEmail: "bob@example.test", consentToJurisdiction: true, signature: "Bob" });
    });

    fireEvent.click(screen.getByRole("button", { name: "权利人已起诉" }));
    await waitFor(() => expect(calls.some((c) => c.path.endsWith("/notice/rights-holder-action"))).toBe(true));

    fireEvent.click(screen.getByRole("button", { name: "维持下架" }));
    dialog = await lastDialog();
    fireEvent.change(within(dialog).getByLabelText("理由"), { target: { value: "Court action" } });
    fireEvent.click(within(dialog).getByRole("button", { name: /OK|确/ }));
    await waitFor(() => {
      const c = calls.find((x) => x.path.endsWith("/notice/decision"));
      expect(c?.body).toMatchObject({ restore: false, reason: "Court action" });
    });

    fireEvent.click(screen.getByRole("button", { name: "查看反通知方联系方式" }));
    dialog = await lastDialog();
    fireEvent.change(within(dialog).getByLabelText("查看理由"), { target: { value: "forward copy" } });
    fireEvent.click(within(dialog).getByRole("button", { name: /查\s*看/ }));
    expect((await screen.findByTestId("counter-contact")).textContent).toContain("bob@example.test");
  });
});
