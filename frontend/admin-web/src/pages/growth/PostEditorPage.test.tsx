import { cleanup, fireEvent, screen, waitFor } from "@testing-library/react";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { calls, renderPage, serve } from "../../test-utils";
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
