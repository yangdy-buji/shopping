import { cleanup, fireEvent, render, screen, waitFor } from "@testing-library/react";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { testT } from "@/test/i18n";
import MyCasesPage from "@/app/account/cases/page";
import CaseDetailPage from "@/app/account/cases/[caseNo]/page";
import NewCasePage from "@/app/account/cases/new/page";
import { caseStatusText, compensationText, dateText } from "@/lib/cs";
import { CaseDetailView, ContactSupportForm, MyCases } from "./cases";

const router = { replace: vi.fn(), push: vi.fn(), refresh: vi.fn() };
vi.mock("next/navigation", () => ({ useRouter: () => router, useSearchParams: () => new URLSearchParams() }));

type Route = { method?: string; path: string; status?: number; body?: unknown };
let routes: Route[] = [];
const calls: { method: string; path: string; body?: Record<string, unknown> }[] = [];

function serve(...r: Route[]) {
  routes = r;
}

beforeEach(() => {
  calls.length = 0;
  router.push.mockReset();
  vi.stubGlobal(
    "fetch",
    vi.fn(async (url: string, init: RequestInit) => {
      const method = init?.method ?? "GET";
      const path = String(url);
      calls.push({ method, path, body: init?.body ? JSON.parse(String(init.body)) : undefined });
      const hit = [...routes].reverse().find((r) => (r.method ?? "GET") === method && path.startsWith(r.path));
      const status = hit?.status ?? (hit ? 200 : 404);
      if (status === 204) return new Response(null, { status });
      return new Response(JSON.stringify(hit?.body ?? { code: "COMMON_NOT_FOUND", message: "Not found" }), {
        status,
        headers: { "content-type": "application/json" },
      });
    }),
  );
});

afterEach(() => {
  cleanup();
  vi.unstubAllGlobals();
});

const usd = (amount: string) => ({ amount, currency: "USD" });
const caseItem = { caseNo: "CS1", type: "INQUIRY", subType: "ORDER_STATUS", subject: "Late package", status: "ASSIGNED", orderNo: "S1", createdAt: "2026-12-10T10:00:00Z" };
const comp = { compensationNo: "CP1", amount: usd("10.00"), payoutMethod: "COUPON", status: "PAID", switchable: true };

describe("客服文案", () => {
  it("状态、赔付与时间", () => {
    expect(caseStatusText("WAIT_REQUESTER", testT("lib.cs"))).toBe("Waiting for your reply");
    expect(caseStatusText("RESOLVED", testT("lib.cs"))).toBe("Resolved");
    expect(caseStatusText("CLOSED", testT("lib.cs"))).toBe("Closed");
    expect(caseStatusText("NEW", testT("lib.cs"))).toBe("Open");
    expect(compensationText(comp, testT("lib.cs"))).toBe("$10.00 service credit coupon — issued");
    expect(compensationText({ ...comp, payoutMethod: "MANUAL_PAYOUT", status: "PENDING_PAYOUT" }, testT("lib.cs"))).toContain("manual payout — being processed");
    expect(compensationText({ ...comp, status: "REJECTED" }, testT("lib.cs"))).toContain("declined");
    expect(compensationText({ status: "PENDING_APPROVAL" }, testT("lib.cs"))).toContain("under review");
    expect(dateText(undefined)).toBe("");
  });
});

describe("联系客服", () => {
  it("从订单进入提交咨询并跳到服务单", async () => {
    serve({ method: "POST", path: "/api/buyer/v1/cs/cases", body: caseItem });
    render(<ContactSupportForm orderNo="S1" />);
    expect(screen.getByText("Order: S1")).toBeTruthy();
    fireEvent.click(screen.getByRole("button", { name: "Send" }));
    expect(await screen.findByRole("alert")).toBeTruthy();
    fireEvent.change(screen.getByLabelText(/Subject/), { target: { value: "Late package" } });
    fireEvent.change(screen.getByLabelText(/Message/), { target: { value: "It has not arrived" } });
    fireEvent.change(screen.getByLabelText(/What do you need help with/), { target: { value: "AFTERSALE" } });
    fireEvent.click(screen.getByRole("button", { name: "Send" }));
    await waitFor(() => expect(router.push).toHaveBeenCalledWith("/account/cases/CS1"));
    const c = calls.find((x) => x.method === "POST");
    expect(c?.body).toMatchObject({ subType: "AFTERSALE", orderNo: "S1", subject: "Late package", content: "It has not arrived" });
    expect(c?.body?.requestId).toBeTruthy();
  });

  it("提交失败显示后端文案", async () => {
    serve({ method: "POST", path: "/api/buyer/v1/cs/cases", status: 404, body: { code: "CS_ORDER_NOT_OWNED", message: "Order not found." } });
    render(<ContactSupportForm />);
    fireEvent.change(screen.getByLabelText(/Subject/), { target: { value: "Hi" } });
    fireEvent.change(screen.getByLabelText(/Message/), { target: { value: "x" } });
    fireEvent.click(screen.getByRole("button", { name: "Send" }));
    expect(await screen.findByText("Order not found.")).toBeTruthy();
  });
});

describe("我的服务单", () => {
  it("列表、空状态与赔付改打款", async () => {
    serve(
      { path: "/api/buyer/v1/cs/cases", body: { items: [caseItem], total: 1, page: 1, size: 20 } },
      { path: "/api/buyer/v1/cs/compensations", body: [comp] },
      { method: "POST", path: "/api/buyer/v1/cs/compensations/CP1/switch-to-manual", status: 204 },
    );
    render(<MyCases />);
    expect(await screen.findByText("Late package")).toBeTruthy();
    expect(screen.getByText("Open")).toBeTruthy();
    fireEvent.click(await screen.findByRole("button", { name: "Get a payout instead" }));
    expect(await screen.findByText(/pay this out manually/)).toBeTruthy();
  });

  it("后端给了预计回复时间才显示（变更 iteration-5 #493）", async () => {
    const future = new Date(Date.now() + 86_400_000).toISOString();
    serve({
      path: "/api/buyer/v1/cs/cases",
      body: {
        items: [
          { ...caseItem, caseNo: "CS2", expectedReplyBy: future },
          { ...caseItem, caseNo: "CS3" },
        ],
        total: 2,
        page: 1,
        size: 20,
      },
    });
    render(<MyCases />);
    const hints = await screen.findAllByText(/We aim to reply by/);
    expect(hints).toHaveLength(1);
    expect(hints[0].textContent).toContain(dateText(future));
  });

  it("没有服务单；改打款被拒", async () => {
    serve(
      { path: "/api/buyer/v1/cs/cases", body: { items: [], total: 0, page: 1, size: 20 } },
      { path: "/api/buyer/v1/cs/compensations", body: [comp] },
      {
        method: "POST",
        path: "/api/buyer/v1/cs/compensations/CP1/switch-to-manual",
        status: 422,
        body: { code: "CS_COMPENSATION_SWITCH_DENIED", message: "This coupon can no longer be switched to a payout." },
      },
    );
    render(<MyCases />);
    expect(await screen.findByText("No support requests")).toBeTruthy();
    fireEvent.click(await screen.findByRole("button", { name: "Get a payout instead" }));
    expect(await screen.findByText("This coupon can no longer be switched to a payout.")).toBeTruthy();
  });

  it("加载失败可重试", async () => {
    serve({ path: "/api/buyer/v1/cs/cases", status: 500, body: { code: "COMMON_INTERNAL", message: "Boom" } });
    render(<MyCases />);
    expect(await screen.findByText(/Boom/)).toBeTruthy();
  });
});

describe("服务单详情", () => {
  it("消息、回复、撤回", async () => {
    serve(
      {
        path: "/api/buyer/v1/cs/cases/CS1",
        body: {
          summary: caseItem,
          messages: [
            { eventType: "REQUESTER_REPLY", fromSupport: false, content: "Where is it?", at: "2026-12-10T10:00:00Z" },
            { eventType: "REPLY", fromSupport: true, content: "It ships today", at: "2026-12-10T11:00:00Z" },
            { eventType: "CREATED", fromSupport: false, at: "2026-12-10T10:00:00Z" },
          ],
          compensations: [],
          actions: ["REPLY", "WITHDRAW"],
        },
      },
      { method: "POST", path: "/api/buyer/v1/cs/cases/CS1/replies", status: 204 },
      { method: "POST", path: "/api/buyer/v1/cs/cases/CS1/withdraw", status: 204 },
    );
    render(<CaseDetailView caseNo="CS1" />);
    expect(await screen.findByText("It ships today")).toBeTruthy();
    expect(screen.getByText(/Customer service ·/)).toBeTruthy();
    fireEvent.change(screen.getByLabelText("Add a reply"), { target: { value: "Thanks" } });
    fireEvent.click(screen.getByRole("button", { name: "Send reply" }));
    expect(await screen.findByText("Your reply was sent.")).toBeTruthy();
    expect(calls.find((c) => c.path.endsWith("/replies"))?.body).toMatchObject({ content: "Thanks" });
    fireEvent.click(screen.getByRole("button", { name: "Withdraw request" }));
    expect(await screen.findByText("Your request was withdrawn.")).toBeTruthy();
  });

  it("结案后评价与赔付", async () => {
    serve(
      {
        path: "/api/buyer/v1/cs/cases/CS1",
        body: { summary: { ...caseItem, status: "RESOLVED" }, resolutionSummary: "Refunded", messages: [], compensations: [comp], actions: ["REPLY", "RATE"] },
      },
      { method: "POST", path: "/api/buyer/v1/cs/cases/CS1/rating", status: 409, body: { code: "CS_WINDOW_CLOSED", message: "This action is no longer available for this case." } },
    );
    render(<CaseDetailView caseNo="CS1" />);
    expect(await screen.findByText("Resolution: Refunded")).toBeTruthy();
    expect(screen.getByText(/service credit coupon/)).toBeTruthy();
    fireEvent.change(screen.getByLabelText("How did we do?"), { target: { value: "4" } });
    fireEvent.click(screen.getByRole("button", { name: "Submit rating" }));
    expect(await screen.findByText("This action is no longer available for this case.")).toBeTruthy();
    expect(calls.find((c) => c.path.endsWith("/rating"))?.body).toMatchObject({ score: 4 });
  });

  it("加载失败", async () => {
    serve();
    render(<CaseDetailView caseNo="CS9" />);
    expect(await screen.findByText(/Not found/)).toBeTruthy();
  });
});

describe("页面", () => {
  it("服务单页面需要登录", async () => {
    serve({ path: "/api/buyer/v1/auth/session", status: 401, body: { code: "COMMON_UNAUTHENTICATED", message: "Please sign in" } });
    render(<MyCasesPage />);
    render(await CaseDetailPage({ params: Promise.resolve({ caseNo: "CS1" }) }));
    render(await NewCasePage({ searchParams: Promise.resolve({ orderNo: "S1" }) }));
    render(await NewCasePage({ searchParams: Promise.resolve({}) }));
    await waitFor(() => expect(router.replace).toHaveBeenCalled());
  });
});
