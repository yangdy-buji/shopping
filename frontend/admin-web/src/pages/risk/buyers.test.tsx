import { cleanup, fireEvent, screen, waitFor, within } from "@testing-library/react";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { calls, lastDialog, pick, renderPage, serve } from "../../test-utils";
import { BuyersPage } from "./BuyersPage";

const normal = {
  userId: "2100000000000000001",
  maskedEmail: "j***@example.com",
  nickname: "Jane",
  status: "NORMAL",
  accountStatus: "ACTIVE",
  registerSource: "OTP",
  createdAt: "2026-11-01T00:00:00Z",
  lastLoginAt: "2026-11-10T00:00:00Z",
  version: 3,
};
const banned = { ...normal, userId: "2100000000000000002", maskedEmail: "b***@example.com", nickname: undefined, status: "BANNED", version: 5 };

const list = { items: [normal, banned], total: 2, page: 1, size: 20 };

function routes(permissions: string[]) {
  serve(
    { path: "/api/admin/v1/session", body: { staffId: "9", name: "ops", permissions } },
    { method: "POST", path: `/api/admin/v1/buyers/${normal.userId}/ban`, body: { ...normal, status: "BANNED", version: 4 } },
    { method: "POST", path: `/api/admin/v1/buyers/${banned.userId}/unban`, body: { ...banned, status: "NORMAL" } },
    {
      path: `/api/admin/v1/buyers/${banned.userId}`,
      body: { buyer: banned, history: [{ action: "user:buyer:ban", reason: "chargeback fraud", operatorId: "9", createdAt: "2026-11-10T00:00:00Z" }] },
    },
    { path: `/api/admin/v1/buyers/${normal.userId}`, body: { buyer: normal, history: [] } },
    { method: "POST", path: "/api/admin/v1/buyers/search", body: list },
  );
}

describe("买家账号", () => {
  beforeEach(() => {
    calls.length = 0;
  });
  afterEach(() => {
    cleanup();
    vi.unstubAllGlobals();
  });

  it("列表只显示掩码邮箱，按邮箱、id 与状态查询", async () => {
    routes(["user:read"]);
    renderPage(<BuyersPage />);
    expect(await screen.findByText("j***@example.com")).toBeTruthy();
    expect(screen.getByText("已封禁")).toBeTruthy();
    fireEvent.change(screen.getByLabelText("邮箱"), { target: { value: " Jane@Example.com " } });
    fireEvent.change(screen.getByLabelText("买家 ID"), { target: { value: "42" } });
    await pick("状态", "已封禁");
    fireEvent.click(screen.getByRole("button", { name: /查\s*询/ }));
    await waitFor(() =>
      expect(calls.filter((c) => c.path === "/api/admin/v1/buyers/search").map((c) => c.body)).toContainEqual({
        page: 1,
        size: 20,
        email: "Jane@Example.com",
        userId: "42",
        status: "BANNED",
      }),
    );
    expect(calls.every((c) => !c.path.includes("Example.com"))).toBe(true);
  });

  it("只有 user:read 时详情不显示封禁按钮", async () => {
    routes(["user:read"]);
    renderPage(<BuyersPage />);
    fireEvent.click((await screen.findAllByRole("button", { name: /详\s*情/ }))[0]);
    const drawer = await lastDialog();
    expect(await within(drawer).findByText("j***@example.com")).toBeTruthy();
    expect(within(drawer).queryByRole("button", { name: /封\s*禁/ })).toBeNull();
    expect(within(drawer).getByText("暂无记录")).toBeTruthy();
  });

  it("有 ext:tag 权限时可给会员打测试标、撤标（变更 iteration-5 #1056）", async () => {
    const path = `/api/admin/v1/tags/entities/USER/${normal.userId}`;
    const test = { entityType: "USER", entityId: normal.userId, code: "plat.test", value: "", status: "ACTIVE" };
    serve(
      { path: "/api/admin/v1/session", body: { staffId: "9", name: "ops", permissions: ["user:read", "ext:tag"] } },
      {
        path: "/api/admin/v1/tags/definitions",
        body: [
          { code: "plat.test", status: "ACTIVE", valueType: "BOOL", targets: ["USER"], writableBy: ["OPS"] },
          { code: "plat.oversize", status: "ACTIVE", valueType: "BOOL", targets: ["OFFER"], writableBy: ["OPS"] },
        ],
      },
      { method: "DELETE", path: `${path}/plat.test`, body: [] },
      { method: "POST", path, body: [test] },
      { path, body: [] },
      { path: `/api/admin/v1/buyers/${normal.userId}`, body: { buyer: normal, history: [] } },
      { method: "POST", path: "/api/admin/v1/buyers/search", body: list },
    );
    renderPage(<BuyersPage />);
    fireEvent.click((await screen.findAllByRole("button", { name: /详\s*情/ }))[0]);
    const drawer = await lastDialog();
    expect(await within(drawer).findByText("还没有会员标")).toBeTruthy();
    await pick("会员标", "plat.test");
    fireEvent.click(within(drawer).getByRole("button", { name: /打\s*标/ }));
    await waitFor(() => expect(calls.find((c) => c.method === "POST" && c.path === path)?.body).toEqual({ code: "plat.test" }));
    fireEvent.click(await within(drawer).findByRole("button", { name: /撤\s*标/ }));
    fireEvent.click(await screen.findByRole("button", { name: /确\s*定|OK/ }));
    await waitFor(() => expect(calls.some((c) => c.method === "DELETE" && c.path === `${path}/plat.test`)).toBe(true));
  });

  it("封禁须填写原因，带版本与幂等键提交", async () => {
    routes(["user:read", "user:ban"]);
    renderPage(<BuyersPage />);
    fireEvent.click((await screen.findAllByRole("button", { name: /详\s*情/ }))[0]);
    const drawer = await lastDialog();
    fireEvent.click(await within(drawer).findByRole("button", { name: /封\s*禁/ }));
    const modal = await lastDialog();
    const ok = within(modal).getByRole("button", { name: /封\s*禁/ });
    expect(ok.hasAttribute("disabled")).toBe(true);
    fireEvent.change(within(modal).getByLabelText("原因"), { target: { value: " chargeback fraud " } });
    fireEvent.click(within(modal).getByRole("button", { name: /封\s*禁/ }));
    await waitFor(() => expect(calls.some((c) => c.method === "POST" && c.path.endsWith("/ban"))).toBe(true));
    expect(calls.find((c) => c.method === "POST" && c.path.endsWith("/ban"))!.body).toEqual({ reason: "chargeback fraud", version: 3 });
  });

  it("已封禁的买家显示操作记录并可解封", async () => {
    routes(["*"]);
    renderPage(<BuyersPage />);
    fireEvent.click((await screen.findAllByRole("button", { name: /详\s*情/ }))[1]);
    const drawer = await lastDialog();
    expect(await within(drawer).findByText(/chargeback fraud/)).toBeTruthy();
    fireEvent.click(within(drawer).getByRole("button", { name: /解\s*封/ }));
    const modal = await lastDialog();
    fireEvent.change(within(modal).getByLabelText("原因"), { target: { value: "appeal accepted" } });
    fireEvent.click(within(modal).getByRole("button", { name: /解\s*封/ }));
    await waitFor(() => expect(calls.some((c) => c.method === "POST" && c.path.endsWith("/unban"))).toBe(true));
    expect(calls.find((c) => c.method === "POST" && c.path.endsWith("/unban"))!.body).toEqual({ reason: "appeal accepted", version: 5 });
  });

  it("版本冲突（UAT E31）：提示数据已更新并刷新详情，重试换新的幂等键", async () => {
    serve(
      { path: "/api/admin/v1/session", body: { staffId: "9", name: "ops", permissions: ["*"] } },
      {
        method: "POST",
        path: `/api/admin/v1/buyers/${normal.userId}/ban`,
        status: 409,
        body: { code: "COMMON_CONFLICT", message: "The resource was modified. Please refresh and try again." },
      },
      { path: `/api/admin/v1/buyers/${normal.userId}`, body: { buyer: normal, history: [] } },
      { method: "POST", path: "/api/admin/v1/buyers/search", body: list },
    );
    renderPage(<BuyersPage />);
    fireEvent.click((await screen.findAllByRole("button", { name: /详\s*情/ }))[0]);
    const drawer = await lastDialog();
    fireEvent.click(await within(drawer).findByRole("button", { name: /封\s*禁/ }));
    const modal = await lastDialog();
    fireEvent.change(within(modal).getByLabelText("原因"), { target: { value: "fraud" } });
    const detailLoads = () => calls.filter((c) => c.method === "GET" && c.path === `/api/admin/v1/buyers/${normal.userId}`).length;
    const before = detailLoads();
    fireEvent.click(within(modal).getByRole("button", { name: /封\s*禁/ }));
    expect(await screen.findByText("数据已更新，请刷新后重试")).toBeTruthy();
    await waitFor(() => expect(detailLoads()).toBeGreaterThan(before));
    expect(screen.queryByText("操作失败")).toBeNull();
  });
});
