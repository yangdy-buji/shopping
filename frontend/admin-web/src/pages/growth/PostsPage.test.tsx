import { cleanup, fireEvent, screen, waitFor, within } from "@testing-library/react";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { calls, lastDialog, renderPage, serve } from "../../test-utils";
import { AccountsPage } from "./AccountsPage";
import { CampaignsPage } from "./CampaignsPage";
import { PostsPage } from "./PostsPage";

const session = {
  path: "/api/admin/v1/session",
  body: { accountId: "2", permissions: ["growth:read", "growth:edit", "growth:account"] },
};
const status = { path: "/api/admin/v1/growth/status", body: { enabled: true, aiCreative: true, renderAvailable: true } };
const accounts = {
  path: "/api/admin/v1/growth/accounts",
  body: [{ accountId: "31", platform: "PINTEREST", handle: "vsmall", dailyCap: 3, status: "ACTIVE", warmingUp: true, version: 0 }],
};
const campaigns = {
  path: "/api/admin/v1/growth/campaigns",
  body: [{ campaignId: "41", code: "bf2026_kitchen", name: "BF Kitchen", budget: 100, status: "ACTIVE", version: 2 }],
};

describe("社媒帖子、账号与活动", () => {
  beforeEach(() => {
    calls.length = 0;
  });
  afterEach(() => {
    cleanup();
    vi.unstubAllGlobals();
  });

  it("帖子列表与新建（自动带上同平台账号）", async () => {
    serve(
      { method: "POST", path: "/api/admin/v1/growth/posts", body: { postId: "9", status: "DRAFT" } },
      session,
      status,
      accounts,
      campaigns,
      {
        path: "/api/admin/v1/growth/posts",
        body: { items: [{ postId: "8", status: "IN_REVIEW", topic: "Mugs", platforms: ["PINTEREST"], version: 1 }], total: 1, page: 1, size: 20 },
      },
    );
    renderPage(<PostsPage />, "/", { "/growth/posts/9": "editor" });
    expect(await screen.findByText("Mugs")).toBeTruthy();
    expect(screen.getByText("待审核")).toBeTruthy();
    await waitFor(() => expect(calls.some((c) => c.path.startsWith("/api/admin/v1/growth/accounts"))).toBe(true));
    fireEvent.click(screen.getByRole("button", { name: "新建帖子" }));
    const dialog = await lastDialog();
    fireEvent.change(within(dialog).getByLabelText("主题"), { target: { value: "Cozy mugs" } });
    fireEvent.change(within(dialog).getByLabelText("引用商品 ID（逗号分隔，最多 10 个）"), { target: { value: "501, 502" } });
    fireEvent.click(within(dialog).getByRole("button", { name: "生成草稿" }));
    await waitFor(() => expect(calls.some((c) => c.method === "POST")).toBe(true));
    expect(calls.find((c) => c.method === "POST")?.body).toMatchObject({
      topic: "Cozy mugs",
      productIds: ["501", "502"],
      platforms: ["PINTEREST", "INSTAGRAM"],
      accountIds: ["31", ""],
      useAi: true,
    });
    expect(await screen.findByText("editor")).toBeTruthy();
  });

  it("社媒账号：列表显示预热期，添加账号", async () => {
    serve({ method: "POST", path: "/api/admin/v1/growth/accounts", body: {} }, session, status, accounts);
    renderPage(<AccountsPage />);
    expect(await screen.findByText("@vsmall")).toBeTruthy();
    expect(screen.getByText("预热期")).toBeTruthy();
    fireEvent.click(screen.getByRole("button", { name: "添加账号" }));
    const dialog = await lastDialog();
    fireEvent.change(within(dialog).getByLabelText("账号名（不带 @）"), { target: { value: "vsmall_ig" } });
    fireEvent.click(within(dialog).getByRole("button", { name: /OK|确定|确 定/ }));
    await waitFor(() => expect(calls.some((c) => c.method === "POST")).toBe(true));
    expect(calls.find((c) => c.method === "POST")?.body).toMatchObject({ platform: "PINTEREST", handle: "vsmall_ig", dailyCap: 3 });
  });

  it("引流活动：修改时编码不能改，带版本", async () => {
    serve({ method: "PUT", path: "/api/admin/v1/growth/campaigns/41", body: {} }, session, status, campaigns);
    renderPage(<CampaignsPage />);
    expect(await screen.findByText("bf2026_kitchen")).toBeTruthy();
    fireEvent.click(screen.getByRole("button", { name: /修\s?改/ }));
    const dialog = await lastDialog();
    expect((within(dialog).getByLabelText("编码（utm_campaign）") as HTMLInputElement).disabled).toBe(true);
    fireEvent.change(within(dialog).getByLabelText("名称"), { target: { value: "BF Kitchen 2" } });
    fireEvent.click(within(dialog).getByRole("button", { name: /OK|确定|确 定/ }));
    await waitFor(() => expect(calls.some((c) => c.method === "PUT")).toBe(true));
    expect(calls.find((c) => c.method === "PUT")?.body).toMatchObject({ code: "bf2026_kitchen", name: "BF Kitchen 2", version: 2 });
  });
});
