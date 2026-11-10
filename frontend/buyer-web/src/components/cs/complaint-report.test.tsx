import { cleanup, fireEvent, render, screen, waitFor } from "@testing-library/react";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { testT } from "@/test/i18n";
import ReportPage from "@/app/report/page";
import { rulingText } from "@/lib/cs";
import { CaseDetailView } from "./cases";
import { ComplaintForm } from "./complaint-form";
import { ReportForm } from "./report-form";

/** 迭代 5 切片 5D：投诉表单、服务单裁决展示、公开举报 / DMCA 表单。 */
const router = { replace: vi.fn(), push: vi.fn(), refresh: vi.fn() };
vi.mock("next/navigation", () => ({ useRouter: () => router, useSearchParams: () => new URLSearchParams() }));

type Route = { method?: string; path: string; status?: number; body?: unknown };
let routes: Route[] = [];
const calls: { method: string; path: string; body?: Record<string, unknown> }[] = [];
const serve = (...r: Route[]) => {
  routes = r;
};

beforeEach(() => {
  calls.length = 0;
  router.push.mockReset();
  vi.stubGlobal(
    "fetch",
    vi.fn(async (url: string, init: RequestInit) => {
      const method = init?.method ?? "GET";
      const path = String(url);
      calls.push({ method, path, body: init?.body && typeof init.body === "string" ? JSON.parse(init.body) : undefined });
      const hit = [...routes].reverse().find((r) => (r.method ?? "GET") === method && path.startsWith(r.path));
      const status = hit?.status ?? (hit ? 200 : 404);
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

describe("投诉", () => {
  it("从订单行选商品、上传证据并提交，跳到服务单", async () => {
    serve(
      { path: "/api/buyer/v1/orders/S1", body: { orderNo: "S1", lines: [{ itemId: "1", offerId: "7001", title: "Kettle" }] } },
      { method: "POST", path: "/api/buyer/v1/cs/complaints", body: { caseNo: "CS9" } },
      { method: "POST", path: "/api/buyer/v1/cs/complaints/evidence-uploads", body: { fileKey: "cs/complaint/9/a.jpg", uploadUrl: "https://s3/put" } },
      { method: "PUT", path: "https://s3/put", body: {} },
    );
    render(<ComplaintForm orderNo="S1" />);
    expect(await screen.findByRole("option", { name: "Kettle" })).toBeTruthy();
    fireEvent.click(screen.getByRole("button", { name: "Submit complaint" }));
    expect((await screen.findByRole("alert")).textContent).toContain("choose a reason");
    fireEvent.change(screen.getByLabelText(/Reason/), { target: { value: "COUNTERFEIT" } });
    fireEvent.change(screen.getByLabelText(/What happened/), { target: { value: "Fake logo" } });
    const file = new File(["x"], "a.jpg", { type: "image/jpeg" });
    fireEvent.change(screen.getByLabelText(/Photos or video/), { target: { files: [file] } });
    expect(await screen.findByText("1 file(s) added")).toBeTruthy();
    fireEvent.click(screen.getByRole("button", { name: "Submit complaint" }));
    await waitFor(() => expect(router.push).toHaveBeenCalledWith("/account/cases/CS9"));
    const post = calls.find((c) => c.method === "POST" && c.path === "/api/buyer/v1/cs/complaints");
    expect(post?.body).toMatchObject({
      orderNo: "S1",
      target: "OFFER",
      offerId: "7001",
      reasonCode: "COUNTERFEIT",
      description: "Fake logo",
      evidenceFileKeys: ["cs/complaint/9/a.jpg"],
    });
    expect(post?.body?.requestId).toBeTruthy();
  });

  it("投诉配送时不带商品", async () => {
    serve(
      { path: "/api/buyer/v1/orders/S2", body: { orderNo: "S2", lines: [] } },
      { method: "POST", path: "/api/buyer/v1/cs/complaints", body: { caseNo: "CS10" } },
    );
    render(<ComplaintForm orderNo="S2" />);
    fireEvent.click(screen.getByLabelText("The delivery"));
    fireEvent.change(screen.getByLabelText(/Reason/), { target: { value: "DELIVERY" } });
    fireEvent.change(screen.getByLabelText(/What happened/), { target: { value: "Late" } });
    fireEvent.click(screen.getByRole("button", { name: "Submit complaint" }));
    await waitFor(() => expect(router.push).toHaveBeenCalledWith("/account/cases/CS10"));
    const post = calls.find((c) => c.method === "POST" && c.path === "/api/buyer/v1/cs/complaints");
    expect(post?.body?.target).toBe("DELIVERY");
    expect(post?.body?.offerId).toBeUndefined();
  });

  it("服务单显示裁决结果与理由", async () => {
    expect(rulingText("SUPPORT_COMPLAINANT", testT("lib.cs"))).toBe("We upheld your complaint");
    expect(rulingText("REJECT", testT("lib.cs"))).toBe("We could not support your complaint");
    expect(rulingText(undefined, testT("lib.cs"))).toBeNull();
    serve({
      path: "/api/buyer/v1/cs/cases/CS9",
      body: {
        summary: { caseNo: "CS9", type: "COMPLAINT", subject: "Complaint about order S1", status: "RESOLVED" },
        messages: [],
        compensations: [],
        actions: [],
        complaint: { target: "OFFER", reasonCode: "COUNTERFEIT", description: "Fake logo", evidenceUrls: ["https://s3/a"], ruling: "SUPPORT_COMPLAINANT", rulingReason: "Confirmed counterfeit." },
      },
    });
    render(<CaseDetailView caseNo="CS9" />);
    expect((await screen.findByTestId("complaint-ruling")).textContent).toContain("We upheld your complaint. Confirmed counterfeit.");
    expect(screen.getByText("1 file(s) attached")).toBeTruthy();
  });
});

describe("举报与侵权通知", () => {
  it("违禁举报只需说明与邮箱", async () => {
    serve({ method: "POST", path: "/api/buyer/v1/cs/reports", body: { caseNo: "CS20", caseType: "REPORT", created: true } });
    render(<ReportForm offerId="7001" />);
    fireEvent.change(screen.getByLabelText(/What is wrong/), { target: { value: "Banned item" } });
    fireEvent.change(screen.getByLabelText(/^Your email/), { target: { value: "r@example.test" } });
    fireEvent.click(screen.getByRole("button", { name: "Submit report" }));
    expect((await screen.findByTestId("report-received")).textContent).toContain("CS20");
    const post = calls.find((c) => c.path === "/api/buyer/v1/cs/reports");
    expect(post?.body).toMatchObject({ kind: "PROHIBITED_ITEM", offerIds: ["7001"], description: "Banned item", email: "r@example.test" });
    expect(post?.body?.signature).toBeUndefined();
  });

  it("DMCA 通知：要素缺失时按字段提示，补齐后提交全部要素", async () => {
    serve({
      method: "POST",
      path: "/api/buyer/v1/cs/reports",
      status: 400,
      body: { code: "COMMON_INVALID_ARGUMENT", message: "Required information is missing: signature.", details: { field: "signature" } },
    });
    render(<ReportForm defaultKind="COPYRIGHT" />);
    expect(screen.getByLabelText(/Electronic signature/)).toBeTruthy();
    fireEvent.change(screen.getByLabelText(/Link\(s\) to the infringing material/), {
      target: { value: "https://shop.test/p/a https://shop.test/p/b" },
    });
    fireEvent.change(screen.getByLabelText(/copyrighted work or trademark/), { target: { value: "My photos" } });
    fireEvent.change(screen.getByLabelText(/^Full name/), { target: { value: "Ann" } });
    fireEvent.change(screen.getByLabelText(/^Email/), { target: { value: "ann@example.test" } });
    fireEvent.change(screen.getByLabelText(/^Phone/), { target: { value: "+1 555" } });
    fireEvent.change(screen.getByLabelText(/^Mailing address/), { target: { value: "1 Main St" } });
    fireEvent.click(screen.getByLabelText(/good-faith belief/));
    fireEvent.click(screen.getByLabelText(/under penalty of perjury/));
    fireEvent.click(screen.getByRole("button", { name: "Submit report" }));
    expect((await screen.findByRole("alert")).textContent).toBe("Please add your electronic signature.");
    serve({ method: "POST", path: "/api/buyer/v1/cs/reports", body: { caseNo: "CS21", caseType: "IP_NOTICE", created: true } });
    fireEvent.change(screen.getByLabelText(/Electronic signature/), { target: { value: "Ann" } });
    fireEvent.click(screen.getByRole("button", { name: "Submit report" }));
    expect((await screen.findByTestId("report-received")).textContent).toContain("CS21");
    const posts = calls.filter((c) => c.path === "/api/buyer/v1/cs/reports");
    expect(posts[1].body).toMatchObject({
      kind: "COPYRIGHT",
      infringingUrls: ["https://shop.test/p/a", "https://shop.test/p/b"],
      workDescription: "My photos",
      name: "Ann",
      email: "ann@example.test",
      phone: "+1 555",
      address: "1 Main St",
      goodFaithStatement: true,
      accuracyStatement: true,
      signature: "Ann",
    });
    expect(posts[1].body?.requestId).toBe(posts[0].body?.requestId);
  });

  it("举报页只接受数字商品 id 与已知类型", async () => {
    render(await ReportPage({ searchParams: Promise.resolve({ offerId: "12<script>", kind: "COPYRIGHT" }) }));
    expect(screen.queryByText(/Item ID/)).toBeNull();
    expect((screen.getByLabelText("What are you reporting?") as HTMLSelectElement).value).toBe("COPYRIGHT");
    cleanup();
    render(await ReportPage({ searchParams: Promise.resolve({ offerId: "7001", kind: "nope" }) }));
    expect(screen.getByText("Item ID: 7001")).toBeTruthy();
    expect((screen.getByLabelText("What are you reporting?") as HTMLSelectElement).value).toBe("PROHIBITED_ITEM");
  });
});
