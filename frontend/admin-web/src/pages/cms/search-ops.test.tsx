import { cleanup, fireEvent, screen, waitFor } from "@testing-library/react";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { calls, renderPage, serve } from "../../test-utils";
import { dateInput, parseIds, SearchOpsPage, toRuleRequest, windowIso } from "./SearchOpsPage";

const OPS = "/api/admin/v1/search/ops";

const status = { breakerState: "CLOSED", forcedDegraded: false, indexAvailable: true, sitemapActive: 12, sitemapRetired: 1, sitemapPublished: true };

function baseRoutes() {
  return [
    { path: `${OPS}/status`, body: status },
    { path: `${OPS}/query-report`, body: { items: [{ query: "no such mug", searchCount: 9, zeroResultCount: 7, clickCount: 0 }], total: 1, page: 1, size: 20 } },
    { path: `${OPS}/synonyms`, body: [{ id: "1", terms: "tumbler, travel mug", status: "ACTIVE", version: 2, updatedAt: "2026-11-04T00:00:00Z" }] },
    { path: `${OPS}/term-rules`, body: [{ id: "5", query: "deals", action: "REDIRECT", url: "/c/deals-1", productIds: [], status: "ACTIVE", version: 1 }] },
    { path: `${OPS}/hot-terms`, body: [{ id: "8", term: "air fryer", source: "STAT", sort: 1000, status: "ACTIVE", version: 0 }] },
    { path: `${OPS}/suggest-terms`, body: [{ id: "9", term: "mugs", action: "HIDE", weight: 100, status: "ACTIVE", version: 0 }] },
  ];
}

describe("搜索运营", () => {
  beforeEach(() => {
    calls.length = 0;
  });
  afterEach(() => {
    cleanup();
    vi.unstubAllGlobals();
  });

  it("默认看零结果报表与运行状态", async () => {
    serve(...baseRoutes());
    renderPage(<SearchOpsPage />);
    await screen.findByText("no such mug");
    expect(screen.getByText("已生成")).toBeTruthy();
    expect(calls.some((c) => c.path.includes("query-report") && c.path.includes("zeroOnly=true"))).toBe(true);
    expect(screen.queryByText("搜索正在降级或索引不可用")).toBeNull();
  });

  it("降级时给出提示", async () => {
    serve({ path: `${OPS}/status`, body: { ...status, forcedDegraded: true } }, ...baseRoutes().slice(1));
    renderPage(<SearchOpsPage />);
    await screen.findByText("搜索正在降级或索引不可用");
  });

  it("新建同义词、下线、立即生效", async () => {
    serve(
      { method: "POST", path: `${OPS}/synonyms/apply`, status: 202, body: { index: "item_v2" } },
      { method: "POST", path: `${OPS}/synonyms`, status: 201, body: { id: "2" } },
      { method: "PUT", path: `${OPS}/synonyms/1`, body: { id: "1" } },
      ...baseRoutes(),
    );
    renderPage(<SearchOpsPage />);
    fireEvent.click(await screen.findByRole("tab", { name: "同义词" }));
    await screen.findByText("tumbler, travel mug");

    fireEvent.click(screen.getByRole("button", { name: "下线" }));
    await waitFor(() => expect(calls.some((c) => c.method === "PUT" && c.path.endsWith("/synonyms/1"))).toBe(true));
    expect(calls.find((c) => c.method === "PUT")?.body).toEqual({ terms: "tumbler, travel mug", status: "OFFLINE", version: 2 });

    fireEvent.click(screen.getByRole("button", { name: "立即生效（重建索引）" }));
    await waitFor(() => expect(calls.some((c) => c.method === "POST" && c.path.endsWith("/synonyms/apply"))).toBe(true));

    fireEvent.click(screen.getByRole("button", { name: "新建同义词" }));
    fireEvent.change(await screen.findByLabelText("等价词"), { target: { value: "sofa, couch" } });
    fireEvent.click(screen.getByRole("button", { name: /保\s*存/ }));
    await waitFor(() => expect(calls.some((c) => c.method === "POST" && c.path.endsWith("/synonyms"))).toBe(true));
    expect(calls.find((c) => c.method === "POST" && c.path.endsWith("/synonyms"))?.body).toEqual({ terms: "sofa, couch", status: "ACTIVE" });
  });

  it("搜索词干预列表显示动作与内容，编辑后提交 version", async () => {
    serve({ method: "PUT", path: `${OPS}/term-rules/5`, body: { id: "5" } }, ...baseRoutes());
    renderPage(<SearchOpsPage />);
    fireEvent.click(await screen.findByRole("tab", { name: "搜索词干预" }));
    await screen.findByText("/c/deals-1");
    expect(screen.getByText("跳转")).toBeTruthy();
    fireEvent.click(screen.getByRole("button", { name: "下线" }));
    await waitFor(() => expect(calls.some((c) => c.method === "PUT")).toBe(true));
    expect(calls.find((c) => c.method === "PUT")?.body).toMatchObject({ query: "deals", action: "REDIRECT", url: "/c/deals-1", status: "OFFLINE", version: 1 });
  });

  it("统计合成的热搜词只能上下线；联想词干预可立即同步", async () => {
    serve({ method: "POST", path: `${OPS}/suggest-terms/sync`, status: 204 }, ...baseRoutes());
    renderPage(<SearchOpsPage />);
    fireEvent.click(await screen.findByRole("tab", { name: "热搜词" }));
    await screen.findByText("air fryer");
    expect(screen.getByText("统计")).toBeTruthy();
    expect(screen.queryByRole("button", { name: "编辑" })).toBeNull();

    fireEvent.click(screen.getByRole("tab", { name: "联想词干预" }));
    await screen.findByText("mugs");
    expect(screen.getByText("隐藏")).toBeTruthy();
    fireEvent.click(screen.getByRole("button", { name: "立即同步" }));
    await waitFor(() => expect(calls.some((c) => c.method === "POST" && c.path.endsWith("/suggest-terms/sync"))).toBe(true));
  });

  it("表单值转换", () => {
    expect(parseIds("1, 2，3 4")).toEqual(["1", "2", "3", "4"]);
    expect(parseIds("  ")).toBeUndefined();
    expect(toRuleRequest({ query: "q", action: "PIN", productIds: "1,2", url: "/x" })).toEqual({ query: "q", action: "PIN", productIds: ["1", "2"] });
    expect(toRuleRequest({ query: "q", action: "BLOCK" })).toEqual({ query: "q", action: "BLOCK", productIds: undefined });
    expect(toRuleRequest({ query: "q", action: "REDIRECT", url: "/x" })).toEqual({ query: "q", action: "REDIRECT", url: "/x" });
    expect(toRuleRequest({ query: "q", action: "BOOST", field: "brand_id", value: "5", factor: 2 })).toEqual({ query: "q", action: "BOOST", field: "brand_id", value: "5", factor: 2 });
    expect(dateInput(new Date(2026, 0, 5))).toBe("2026-01-05");
    expect(windowIso("")).toBeUndefined();
    expect(windowIso("2026-11-04T08:00")).toBe(new Date("2026-11-04T08:00").toISOString());
    expect(toRuleRequest({ query: "q", action: "BLOCK", startAt: "2026-11-04T08:00" }).startAt).toBe(new Date("2026-11-04T08:00").toISOString());
  });

  it("索引重建：有 system:config 才显示（变更 iteration-5 #341）", async () => {
    serve(
      { path: "/api/admin/v1/session", body: { staffId: "1", permissions: ["system:config"] } },
      { method: "POST", path: "/api/admin/v1/search/index/products/301/reindex", status: 204 },
      { method: "POST", path: "/api/admin/v1/search/index/rebuild", status: 202, body: { index: "item_v2" } },
      { path: "/api/admin/v1/search/ops/status", body: status },
      { path: "/api/admin/v1/search/ops/report", body: { items: [], total: 0, page: 1, size: 20 } },
    );
    renderPage(<SearchOpsPage />);
    const box = await screen.findByLabelText("按产品 ID 重建");
    fireEvent.change(box, { target: { value: "301" } });
    fireEvent.keyDown(box, { key: "Enter", code: "Enter", keyCode: 13 });
    await waitFor(() => expect(calls.some((c) => c.path.endsWith("/products/301/reindex"))).toBe(true));
    fireEvent.click(screen.getByRole("button", { name: "全量重建索引" }));
    fireEvent.click(await screen.findByRole("button", { name: /确\s*定|OK/ }));
    await waitFor(() => expect(calls.some((c) => c.path.endsWith("/search/index/rebuild"))).toBe(true));
  });

  it("索引重建：没有权限不显示", async () => {
    serve(
      { path: "/api/admin/v1/session", body: { staffId: "1", permissions: ["search:ops"] } },
      { path: "/api/admin/v1/search/ops/status", body: status },
      { path: "/api/admin/v1/search/ops/report", body: { items: [], total: 0, page: 1, size: 20 } },
    );
    renderPage(<SearchOpsPage />);
    await screen.findByText("sitemap 文件");
    await waitFor(() => expect(calls.some((c) => c.path === "/api/admin/v1/session")).toBe(true));
    expect(screen.queryByLabelText("按产品 ID 重建")).toBeNull();
  });
});
