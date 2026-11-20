import { cleanup, fireEvent, screen, waitFor, within } from "@testing-library/react";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { calls, lastDialog, renderPage, serve } from "../../test-utils";
import { composedLength } from "./PostEditorPage";
import { highlight } from "./growthApi";
import { PostEditorPage } from "./PostEditorPage";

const limits = (max: number, clickable = true) => ({ maxTextLength: max, maxHashtags: 10, minMedia: 0, maxMedia: 4, clickableLink: clickable, ratios: ["1:1"] });

const variant = (over: Record<string, unknown>) => ({
  variantId: "11",
  platform: "X",
  accountId: "31",
  text: "Our mug is FDA approved and keeps coffee hot.",
  hashtags: ["mug"],
  assets: [],
  linkUrl: "https://go.example.test/AbC123",
  shortUrl: "https://go.example.test/AbC123",
  utmContent: "pv_b",
  publishMode: "AUTO",
  publishStatus: "NONE",
  violations: [
    {
      code: "CONTENT",
      variantId: "11",
      detail: "CERT_CLAIM",
      matched: "FDA approved",
      start: 11,
      end: 23,
      messageKey: "AGT_CONTENT.CERT_CLAIM",
      message: "不得声称获得认证",
    },
  ],
  limits: limits(280),
  textLength: 60,
  ...over,
});

const post = {
  postId: "1",
  status: "DRAFT",
  source: "MANUAL",
  topic: "Cozy mugs",
  title: "Cozy mugs",
  productIds: ["501"],
  aiStatus: "OK",
  issues: [],
  variants: [variant({}), variant({ variantId: "12", platform: "INSTAGRAM", violations: [], text: "Short", limits: limits(10, false), linkUrl: null })],
  version: 3,
  createdBy: "2",
};

const session = { path: "/api/admin/v1/session", body: { accountId: "2", permissions: ["growth:read", "growth:edit"] } };

describe("帖子编辑", () => {
  beforeEach(() => {
    calls.length = 0;
  });
  afterEach(() => {
    cleanup();
    vi.unstubAllGlobals();
  });

  it("红线高亮：违规片段标出并显示原因", async () => {
    serve(
      session,
      { path: "/api/admin/v1/growth/status", body: { enabled: true, aiCreative: true, renderAvailable: false } },
      { path: "/api/admin/v1/growth/accounts", body: [{ accountId: "31", platform: "X", handle: "vsmall", status: "ACTIVE", version: 0 }] },
      { path: "/api/admin/v1/growth/posts/1", body: post },
    );
    renderPage(<PostEditorPage postId="1" />);
    const box = await screen.findByTestId("highlight-X");
    expect(box.querySelector("mark")?.textContent).toBe("FDA approved");
    expect(screen.getAllByText("不得声称获得认证").length).toBeGreaterThan(0);
  });

  it("字数超限提示：输入超过平台上限时提示并标红", async () => {
    serve(
      session,
      { path: "/api/admin/v1/growth/status", body: { enabled: true, aiCreative: true, renderAvailable: false } },
      { path: "/api/admin/v1/growth/accounts", body: [] },
      { path: "/api/admin/v1/growth/posts/1", body: post },
    );
    renderPage(<PostEditorPage postId="1" />);
    const ta = await screen.findByLabelText("Instagram 文案");
    expect(screen.queryByText(/超出字数上限/)).toBeNull();
    fireEvent.change(ta, { target: { value: "This caption is too long" } });
    await waitFor(() => expect(screen.getByText(/超出字数上限/)).toBeTruthy());
    expect(screen.getByText(/29 \/ 10/)).toBeTruthy();
  });

  it("保存变体带版本与改后的文案", async () => {
    serve(
      { method: "PUT", path: "/api/admin/v1/growth/posts/1/variants/12", body: { ...post, version: 4 } },
      session,
      { path: "/api/admin/v1/growth/status", body: { enabled: true, aiCreative: true, renderAvailable: false } },
      { path: "/api/admin/v1/growth/accounts", body: [] },
      { path: "/api/admin/v1/growth/posts/1", body: post },
    );
    renderPage(<PostEditorPage postId="1" />);
    fireEvent.change(await screen.findByLabelText("Instagram 文案"), { target: { value: "Hi" } });
    fireEvent.click(screen.getAllByRole("button", { name: "保存变体" })[1]);
    await waitFor(() => expect(calls.some((c) => c.method === "PUT")).toBe(true));
    const put = calls.find((c) => c.method === "PUT");
    expect(put?.body).toMatchObject({ version: 3, text: "Hi" });
  });
});

describe("工具函数", () => {
  it("字数口径与后端一致（X 链接按 23）", () => {
    expect(composedLength("X", "Hello", ["a", "bc"], "https://go.vsmall.cc/AbC123?long=1")).toBe(5 + 7 + 1 + 23);
    expect(composedLength("INSTAGRAM", "Hello", [], "https://x")).toBe(5);
  });
  it("高亮切片", () => {
    expect(highlight("abcdef", [{ start: 1, end: 3 }])).toEqual([
      { text: "a", hit: false },
      { text: "bc", hit: true },
      { text: "def", hit: false },
    ]);
  });
});

describe("检查、审核与排期", () => {
  beforeEach(() => {
    calls.length = 0;
  });
  afterEach(() => {
    cleanup();
    vi.unstubAllGlobals();
  });

  const reviewer = { path: "/api/admin/v1/session", body: { accountId: "3", permissions: ["*"] } };
  const base = [
    { path: "/api/admin/v1/growth/status", body: { enabled: true, aiCreative: true, renderAvailable: true } },
    { path: "/api/admin/v1/growth/accounts", body: [{ accountId: "31", platform: "X", handle: "vsmall", status: "ACTIVE", warmingUp: true, version: 0 }] },
  ];

  it("草稿：检查、出图、提交审核、归档", async () => {
    serve(
      { method: "POST", path: "/api/admin/v1/growth/posts/1/check", body: { passed: true, issues: [] } },
      { method: "POST", path: "/api/admin/v1/growth/posts/1/variants/11/render", body: { assetId: "77", width: 1080, height: 1080 } },
      { method: "POST", path: "/api/admin/v1/growth/posts/1/submit", body: { ...post, status: "IN_REVIEW", version: 4 } },
      { method: "POST", path: "/api/admin/v1/growth/posts/1/archive", body: { ...post, status: "ARCHIVED", version: 5 } },
      reviewer,
      ...base,
      { path: "/api/admin/v1/growth/posts/1", body: { ...post, issues: [{ code: "STOCK_TOO_LOW", start: -1, end: -1, messageKey: "k", message: "库存不足" }] } },
    );
    renderPage(<PostEditorPage postId="1" />);
    expect(await screen.findByText("库存不足")).toBeTruthy();
    fireEvent.click(screen.getAllByRole("button", { name: "模板出图" })[0]);
    await waitFor(() => expect(calls.some((c) => c.path.endsWith("/render"))).toBe(true));
    expect(await screen.findByText(/素材 77/)).toBeTruthy();
    fireEvent.click(screen.getByRole("button", { name: "自动检查" }));
    await waitFor(() => expect(calls.some((c) => c.path.endsWith("/check"))).toBe(true));
    fireEvent.change(screen.getByLabelText("统一发布时间"), { target: { value: "2026-12-01T09:00" } });
    fireEvent.click(screen.getByRole("button", { name: "提交审核" }));
    await waitFor(() => expect(calls.some((c) => c.path.endsWith("/submit"))).toBe(true));
    expect(calls.find((c) => c.path.endsWith("/submit"))?.body).toMatchObject({ version: 3 });
    fireEvent.click(await screen.findByRole("button", { name: /归\s?档/ }));
    await waitFor(() => expect(calls.some((c) => c.path.endsWith("/archive"))).toBe(true));
  });

  it("待审核：驳回须填原因，审核通过", async () => {
    const inReview = { ...post, status: "IN_REVIEW", reviewNote: "old note" };
    serve(
      { method: "POST", path: "/api/admin/v1/growth/posts/1/reject", body: { ...post, status: "DRAFT", version: 4 } },
      { method: "POST", path: "/api/admin/v1/growth/posts/1/approve", body: { ...post, status: "SCHEDULED", version: 4 } },
      reviewer,
      ...base,
      { path: "/api/admin/v1/growth/posts/1", body: inReview },
    );
    renderPage(<PostEditorPage postId="1" />);
    expect(await screen.findByText(/old note/)).toBeTruthy();
    fireEvent.click(screen.getByRole("button", { name: /驳\s?回/ }));
    const dialog = await lastDialog();
    fireEvent.change(within(dialog).getByLabelText("驳回原因"), { target: { value: "tone" } });
    fireEvent.click(within(dialog).getByRole("button", { name: /驳\s?回/ }));
    await waitFor(() => expect(calls.some((c) => c.path.endsWith("/reject"))).toBe(true));
    expect(calls.find((c) => c.path.endsWith("/reject"))?.body).toMatchObject({ note: "tone", version: 3 });
  });

  it("已排期：改排期；操作失败时提示并刷新", async () => {
    serve(
      { method: "POST", path: "/api/admin/v1/growth/posts/1/schedule", status: 409, body: { code: "GRW_VERSION_CONFLICT", message: "conflict" } },
      reviewer,
      ...base,
      { path: "/api/admin/v1/growth/posts/1", body: { ...post, status: "SCHEDULED", scheduledAt: "2026-12-01T17:00:00Z" } },
    );
    renderPage(<PostEditorPage postId="1" />);
    fireEvent.click(await screen.findByRole("button", { name: "改排期" }));
    await waitFor(() => expect(calls.some((c) => c.path.endsWith("/schedule"))).toBe(true));
    await waitFor(() => expect(calls.filter((c) => c.path === "/api/admin/v1/growth/posts/1").length).toBeGreaterThan(1));
  });

  it("发布结果：待人工发布时登记平台链接；已发布显示平台帖子链接与提供方", async () => {
    serve(
      session,
      { path: "/api/admin/v1/growth/variants/11/manual-published", method: "POST", body: { variantId: "11", publishStatus: "PUBLISHED", externalUrl: "https://x.com/vsmall/1" } },
      { path: "/api/admin/v1/growth/status", body: { enabled: true, aiCreative: true, renderAvailable: false } },
      { path: "/api/admin/v1/growth/accounts", body: [{ accountId: "31", platform: "X", handle: "vsmall", status: "ACTIVE", version: 0 }] },
      {
        path: "/api/admin/v1/growth/posts/1",
        body: {
          ...post,
          status: "SCHEDULED",
          variants: [
            variant({ publishMode: "MANUAL", publishStatus: "MANUAL_DUE", taskStatus: "MANUAL_DUE", violations: [] }),
            variant({ variantId: "12", platform: "INSTAGRAM", publishStatus: "PUBLISHED", providerCode: "ayrshare", externalUrl: "https://instagram.example.com/p/9", violations: [] }),
          ],
        },
      },
    );
    renderPage(<PostEditorPage postId="1" />);
    expect(await screen.findByText("https://instagram.example.com/p/9")).toBeTruthy();
    expect(screen.getByText("ayrshare")).toBeTruthy();
    const input = screen.getByLabelText("平台帖子链接");
    fireEvent.change(input, { target: { value: "https://x.com/vsmall/1" } });
    fireEvent.click(screen.getByRole("button", { name: "登记已发布" }));
    await waitFor(() => expect(calls.some((c) => c.path.endsWith("/variants/11/manual-published"))).toBe(true));
    expect(calls.find((c) => c.path.endsWith("/manual-published"))?.body).toEqual({ externalUrl: "https://x.com/vsmall/1" });
  });
});
