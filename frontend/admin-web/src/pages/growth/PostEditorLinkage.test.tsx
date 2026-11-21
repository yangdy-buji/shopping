import { cleanup, fireEvent, screen, waitFor } from "@testing-library/react";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { calls, renderPage, serve } from "../../test-utils";
import { PostEditorPage } from "./PostEditorPage";

const limits = { maxTextLength: 500, maxHashtags: 10, minMedia: 0, maxMedia: 4, clickableLink: true, ratios: ["1:1"] };
const variant = { variantId: "11", platform: "FACEBOOK", accountId: "31", text: "Hi", hashtags: [], assets: [], utmContent: "pv_b", publishMode: "AUTO", publishStatus: "PAUSED", violations: [], limits, textLength: 2 };
const base = { postId: "1", source: "MANUAL", topic: "Fans", title: "Fans", productIds: ["511"], aiStatus: "NONE", issues: [], variants: [variant], version: 4, createdBy: "2" };
const status = { path: "/api/admin/v1/growth/status", body: { enabled: true, aiCreative: false, renderAvailable: false, channelCoupon: true } };
const accounts = { path: "/api/admin/v1/growth/accounts", body: [] };

describe("帖子编辑：暂停与渠道券（平台 SPI G4）", () => {
  beforeEach(() => {
    calls.length = 0;
  });
  afterEach(() => {
    cleanup();
    vi.unstubAllGlobals();
  });

  it("暂停的帖子显示原因；恢复可售后审核人可重新排期", async () => {
    serve(
      { path: "/api/admin/v1/session", body: { accountId: "3", permissions: ["growth:read", "growth:review"] } },
      status,
      accounts,
      { path: "/api/admin/v1/growth/posts/1/coupons", body: { items: [] } },
      { method: "POST", path: "/api/admin/v1/growth/posts/1/resume", body: { ...base, status: "SCHEDULED", variants: [{ ...variant, publishStatus: "QUEUED" }], version: 4 } },
      {
        path: "/api/admin/v1/growth/posts/1",
        body: { ...base, status: "PAUSED", pauseReason: "OFF_SHELF:511", pausedAt: "2026-11-20T01:00:00Z", resumeSuggestedAt: "2026-11-20T02:00:00Z" },
      },
    );
    renderPage(<PostEditorPage postId="1" />);
    expect(await screen.findByText(/商品下架（商品 511）/)).toBeTruthy();
    expect(screen.getByText(/引用商品已恢复可售/)).toBeTruthy();
    fireEvent.click(screen.getByRole("button", { name: "重新排期" }));
    await waitFor(() => expect(calls.some((c) => c.path.endsWith("/resume"))).toBe(true));
    expect(calls.find((c) => c.path.endsWith("/resume"))?.body).toMatchObject({ version: 4 });
  });

  it("草稿生成渠道券码（带模板 ID），列出兑换次数", async () => {
    serve(
      { path: "/api/admin/v1/session", body: { accountId: "2", permissions: ["growth:read", "growth:edit"] } },
      status,
      accounts,
      { method: "POST", path: "/api/admin/v1/growth/posts/1/coupons", body: { items: [] } },
      {
        path: "/api/admin/v1/growth/posts/1/coupons",
        body: { items: [{ variantId: "11", platform: "FACEBOOK", templateId: "77", code: "VSAB12CD", batchNo: "grw-b", maxRedemptions: 200, redemptions: 3, ordersUsed: 1 }] },
      },
      { path: "/api/admin/v1/growth/posts/1", body: { ...base, status: "DRAFT", variants: [{ ...variant, publishStatus: "NONE" }] } },
    );
    renderPage(<PostEditorPage postId="1" />);
    expect(await screen.findByText(/VSAB12CD · 已兑换 3 次 \/ 上限 200 · 下单 1 笔/)).toBeTruthy();
    fireEvent.change(screen.getByLabelText("券模板 ID"), { target: { value: "77" } });
    fireEvent.click(screen.getByRole("button", { name: "生成渠道券码" }));
    await waitFor(() => expect(calls.some((c) => c.method === "POST" && c.path.endsWith("/coupons"))).toBe(true));
    expect(calls.find((c) => c.method === "POST" && c.path.endsWith("/coupons"))?.body).toEqual({ version: 4, templateId: "77" });
  });
});
