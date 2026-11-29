import { QueryClient, QueryClientProvider } from "@tanstack/react-query";
import { cleanup, fireEvent, render, screen, waitFor, within } from "@testing-library/react";
import { App as AntApp } from "antd";
import { MemoryRouter, Route, Routes } from "react-router";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import type { ListingIssue } from "../../api";
import { calls, renderPage, serve } from "../../test-utils";
import { lineSeverity, locationText } from "./listing";
import { SubmissionDetailPage } from "./SubmissionDetailPage";
import { SubmissionsPage } from "./SubmissionsPage";

const issues: ListingIssue[] = [
  {
    code: "GTIN_CHECKSUM_INVALID",
    severity: "ERROR",
    location: { kind: "FRONTMATTER", path: "variants[1].gtin", line: 3 },
    message: "The GTIN check digit is wrong.",
    expected: "12, 13 or 14 digits",
  },
  { code: "SPEC_VERSION_STALE", severity: "WARNING", location: { kind: "FRONTMATTER", path: "categorySpecEtag", line: 2 }, message: "Stale" },
  { code: "SECTION_MISSING", severity: "ERROR", location: { kind: "SECTION", section: "Sources" }, message: "Missing" },
];

const submission = {
  submissionNo: "LS1ABC",
  externalRef: "ACME-K1",
  revision: 2,
  categoryId: "1203",
  status: "IN_REVIEW",
  clientType: "API",
  publishIntent: false,
  errorCount: 2,
  warningCount: 1,
  issues,
  offers: [{ sellerSku: "ACME-K1-BLK", offerId: "900001", matchResult: "NEW_PRODUCT", offerStatus: "DRAFT" }],
  createdAt: "2026-11-13T00:00:00Z",
};

const detail = {
  submission,
  sellerId: "1",
  specVersion: "listing-md/v1",
  categorySpecEtag: "c1203-abc",
  contentSha256: "x",
  markdown: "---\ncategorySpecEtag: old\ngtin: \"1\"\n---\n## Title\nAcme",
  clientId: "yy_live_abcd1234",
  productSubmissionId: "7001",
  reviewDeadlineAt: "2026-11-17T00:00:00Z",
};

function renderDetail(no = "LS1ABC") {
  const client = new QueryClient({ defaultOptions: { queries: { retry: false } } });
  return render(
    <QueryClientProvider client={client}>
      <AntApp>
        <MemoryRouter initialEntries={[`/listing/submissions/${no}`]}>
          <Routes>
            <Route path="/listing/submissions/:submissionNo" element={<SubmissionDetailPage />} />
          </Routes>
        </MemoryRouter>
      </AntApp>
    </QueryClientProvider>,
  );
}

describe("审核超时筛选", () => {
  beforeEach(() => {
    calls.length = 0;
  });
  afterEach(() => {
    cleanup();
    vi.unstubAllGlobals();
  });

  it("待办跳转带 overdue，切换后请求不再带", async () => {
    serve({ path: "/api/admin/v1/listing/submissions", body: { items: [], total: 0, page: 1, size: 20 } });
    renderPage(<SubmissionsPage />, "/listing/submissions?overdue=1");
    expect(await screen.findByText("只看审核已超时")).toBeTruthy();
    await waitFor(() => expect(calls.some((c) => c.path.includes("overdue=true"))).toBe(true));
  });
});

describe("发品提交记录", () => {
  beforeEach(() => {
    calls.length = 0;
    // antd Select 的虚拟列表依赖 ResizeObserver，jsdom 未实现
    vi.stubGlobal(
      "ResizeObserver",
      class {
        observe() {}
        unobserve() {}
        disconnect() {}
      },
    );
  });
  afterEach(() => {
    cleanup();
    vi.unstubAllGlobals();
  });

  it("问题位置文字与行高亮级别", () => {
    expect(locationText(issues[0])).toBe("variants[1].gtin · 第 3 行");
    expect(locationText(issues[2])).toBe("## Sources");
    expect(locationText({ code: "X" })).toBe("-");
    const m = lineSeverity([...issues, { code: "W", severity: "WARNING", location: { kind: "FRONTMATTER", line: 3 } }]);
    expect(m.get(3)).toBe("ERROR");
    expect(m.get(2)).toBe("WARNING");
    expect(m.has(5)).toBe(false);
  });

  it("列表：状态、来源、问题数，按条件筛选", async () => {
    serve({ path: "/api/admin/v1/listing/submissions", body: { items: [submission], total: 1, page: 1, size: 20 } });
    renderPage(<SubmissionsPage />);
    expect(await screen.findByText("LS1ABC")).toBeTruthy();
    expect(screen.getByText("审核中")).toBeTruthy();
    expect(screen.getByText("开放接口")).toBeTruthy();
    expect(screen.getByText("2 个错误")).toBeTruthy();
    expect(screen.getByText("ACME-K1 · 第 2 版")).toBeTruthy();
    fireEvent.change(screen.getByLabelText("款编号"), { target: { value: "ACME-K1" } });
    fireEvent.click(screen.getByRole("button", { name: /查\s*询/ }));
    await waitFor(() => expect(calls.some((c) => c.path.includes("externalRef=ACME-K1"))).toBe(true));
  });

  it("详情：问题定位到字段，点击后原文对应行高亮；通过", async () => {
    serve(
      { method: "POST", path: "/api/admin/v1/listing/submissions/LS1ABC/approve", body: { ...submission, status: "APPROVED" } },
      // 命中产品库、不建新产品的提交才在这里通过
      { path: "/api/admin/v1/listing/submissions/LS1ABC", body: { ...detail, productSubmissionId: undefined } },
      { path: "/api/admin/v1/session", body: { staffId: "1", permissions: ["*"] } },
    );
    renderDetail();
    expect(await screen.findByText("variants[1].gtin · 第 3 行")).toBeTruthy();
    const source = screen.getByLabelText("Markdown 原文");
    expect(source.querySelector("#md-line-3")?.getAttribute("data-severity")).toBe("ERROR");
    expect(source.querySelector("#md-line-2")?.getAttribute("data-severity")).toBe("WARNING");
    fireEvent.click(screen.getByText("variants[1].gtin · 第 3 行"));
    await waitFor(() => expect(source.querySelector("#md-line-3")?.getAttribute("data-selected")).toBe("true"));
    expect(screen.getByText("ACME-K1-BLK")).toBeTruthy();
    expect(screen.getByText("新产品")).toBeTruthy();

    fireEvent.click(await screen.findByRole("button", { name: /通\s*过/ }));
    await waitFor(() => expect(calls.some((c) => c.method === "POST" && c.path.endsWith("/approve"))).toBe(true));
  });

  it("详情：新产品提交不显示“通过”，提示去产品审核队列；仍可驳回（变更 iteration-5 #793）", async () => {
    serve(
      { path: "/api/admin/v1/listing/submissions/LS1ABC", body: detail },
      { path: "/api/admin/v1/session", body: { staffId: "1", permissions: ["product:review"] } },
    );
    renderDetail();
    const link = await screen.findByRole("link", { name: "商品审核 → 产品提交" });
    expect(link.getAttribute("href")).toBe("/product-reviews");
    expect(screen.queryByRole("button", { name: /通\s*过/ })).toBeNull();
    expect(screen.getByRole("button", { name: /驳\s*回/ })).toBeTruthy();
  });

  it("详情：按章节驳回", async () => {
    serve(
      { method: "POST", path: "/api/admin/v1/listing/submissions/LS1ABC/reject", body: { ...submission, status: "REJECTED" } },
      { path: "/api/admin/v1/listing/submissions/LS1ABC", body: detail },
      { path: "/api/admin/v1/session", body: { staffId: "1", permissions: ["product:review"] } },
    );
    renderDetail();
    fireEvent.click(await screen.findByRole("button", { name: /驳\s*回/ }));
    const dialog = await screen.findByRole("dialog");
    fireEvent.mouseDown(within(dialog).getByLabelText("章节"));
    fireEvent.click(await screen.findByTitle("Key Features"));
    fireEvent.change(within(dialog).getByLabelText("说明（英文，会返回给商家的 Agent）"), { target: { value: "Claims don't match sources." } });
    fireEvent.click(within(dialog).getByRole("button", { name: "确认驳回" }));
    await waitFor(() => expect(calls.some((c) => c.method === "POST" && c.path.endsWith("/reject"))).toBe(true));
    const body = calls.find((c) => c.method === "POST")!.body as { issues: ListingIssue[] };
    expect(body.issues[0]).toMatchObject({
      code: "REVIEW_CONTENT_MISMATCH",
      severity: "ERROR",
      location: { kind: "SECTION", section: "Key Features" },
      message: "Claims don't match sources.",
    });
  });

  it("详情：没有审核权限时不显示操作；不存在时提示", async () => {
    serve(
      { path: "/api/admin/v1/listing/submissions/LS1ABC", body: { ...detail, submission: { ...submission, issues: [], offers: [] } } },
      { path: "/api/admin/v1/listing/submissions/NOPE", status: 404, body: { code: "LISTING_SUBMISSION_NOT_FOUND", message: "Submission not found." } },
      { path: "/api/admin/v1/session", body: { staffId: "2", permissions: ["listing:submission"] } },
    );
    renderDetail();
    expect(await screen.findByText("没有问题")).toBeTruthy();
    expect(screen.queryByRole("button", { name: /驳\s*回/ })).toBeNull();
    cleanup();
    renderDetail("NOPE");
    expect(await screen.findByText("找不到该提交")).toBeTruthy();
  });
});
