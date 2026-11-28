import { cleanup, fireEvent, screen, waitFor, within } from "@testing-library/react";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { calls, renderPage, serve } from "../../test-utils";
import { AccountsPage } from "./AccountsPage";
import { AUDIT_ACTION } from "./auditActions";
import { AuditPage } from "./AuditPage";
import { RolesPage } from "./RolesPage";

const roles = [
  { roleId: "1", name: "管理员", permissions: ["*"], preset: true },
  { roleId: "2", name: "自营运营", permissions: ["product:offer"], preset: true },
];
const accounts = {
  items: [
    { accountId: "11", loginEmail: "ops@example.test", name: "Ops", status: "ACTIVE", mfaEnrolled: true, roles: [roles[1]] },
    { accountId: "12", loginEmail: "old@example.test", name: "Old", status: "DISABLED", mfaEnrolled: false, roles: [] },
  ],
  total: 2,
  page: 1,
  size: 20,
};

describe("系统设置", () => {
  beforeEach(() => {
    calls.length = 0;
  });
  afterEach(() => {
    cleanup();
    vi.unstubAllGlobals();
  });

  it("员工账号：列表、停用、启用、新建后显示一次性初始密码", async () => {
    serve(
      { method: "POST", path: "/api/admin/v1/system/accounts/11/disable", status: 204 },
      { method: "POST", path: "/api/admin/v1/system/accounts/12/enable", status: 204 },
      { method: "POST", path: "/api/admin/v1/system/accounts", status: 201, body: { accountId: "13", initialPassword: "Init-Pass-123" } },
      { path: "/api/admin/v1/system/accounts", body: accounts },
      { path: "/api/admin/v1/system/roles", body: roles },
    );
    renderPage(<AccountsPage />);
    expect(await screen.findByText("ops@example.test")).toBeTruthy();
    expect(screen.getByText("待绑定")).toBeTruthy();
    fireEvent.click(screen.getByRole("button", { name: /停\s*用/ }));
    // 停用需二次确认（UX 改造，变更 iteration-5 #800）
    expect(calls.some((c) => c.path.endsWith("/disable"))).toBe(false);
    fireEvent.click(await screen.findByRole("button", { name: /^OK$|确\s*定/ }));
    fireEvent.click(screen.getByRole("button", { name: /启\s*用/ }));
    await waitFor(() => expect(calls.filter((c) => c.method === "POST").length).toBe(2));

    fireEvent.click(screen.getByRole("button", { name: "新建员工" }));
    const dialog = await screen.findByRole("dialog");
    fireEvent.change(within(dialog).getByLabelText("邮箱"), { target: { value: "new@example.test" } });
    fireEvent.change(within(dialog).getByLabelText("姓名"), { target: { value: "New" } });
    fireEvent.click(within(dialog).getByRole("button", { name: /创\s*建/ }));
    expect(await screen.findByText("Init-Pass-123")).toBeTruthy();
    expect(calls.find((c) => c.method === "POST" && c.path === "/api/admin/v1/system/accounts")!.body).toEqual({ loginEmail: "new@example.test", name: "New", roleIds: [] });
  });

  it("员工账号：设置角色与重置密码", async () => {
    serve(
      { method: "PUT", path: "/api/admin/v1/system/accounts/11/roles", status: 204 },
      { method: "POST", path: "/api/admin/v1/system/accounts/11/reset", body: { accountId: "11", initialPassword: "Reset-Pass-456" } },
      { path: "/api/admin/v1/system/accounts", body: accounts },
      { path: "/api/admin/v1/system/roles", body: roles },
    );
    renderPage(<AccountsPage />);
    fireEvent.click((await screen.findAllByRole("button", { name: /角\s*色/ }))[0]);
    const dialog = await screen.findByRole("dialog");
    fireEvent.click(within(dialog).getByRole("button", { name: /保\s*存/ }));
    await waitFor(() => expect(calls.some((c) => c.method === "PUT")).toBe(true));
    expect(calls.find((c) => c.method === "PUT")!.body).toEqual({ roleIds: ["2"] });

    fireEvent.click(screen.getAllByRole("button", { name: /重\s*置/ })[0]);
    fireEvent.click(await screen.findByRole("button", { name: /确\s*定|OK/ }));
    expect(await screen.findByText("Reset-Pass-456")).toBeTruthy();
  });

  it("角色：管理员角色不可编辑，新建角色勾选权限点", async () => {
    serve(
      { method: "POST", path: "/api/admin/v1/system/roles", status: 201, body: { roleId: "9", name: "客服主管", permissions: ["cs:case"] } },
      { path: "/api/admin/v1/system/roles", body: roles },
      { path: "/api/admin/v1/system/permissions", body: [{ code: "cs:case", name: "客服工单", sensitive: false }, { code: "system:account", name: "员工账号", sensitive: true }] },
    );
    renderPage(<RolesPage />);
    expect(await screen.findByText("全部权限")).toBeTruthy();
    expect(screen.getAllByRole("button", { name: /编\s*辑/ })[0]).toHaveProperty("disabled", true);
    fireEvent.click(screen.getByRole("button", { name: "新建角色" }));
    const dialog = await screen.findByRole("dialog");
    fireEvent.change(within(dialog).getByLabelText("角色名称"), { target: { value: "客服主管" } });
    fireEvent.click(await within(dialog).findByLabelText("客服工单"));
    expect(within(dialog).getByText("员工账号（敏感）")).toBeTruthy();
    fireEvent.click(within(dialog).getByRole("button", { name: /保\s*存/ }));
    await waitFor(() => expect(calls.some((c) => c.method === "POST")).toBe(true));
    expect(calls.find((c) => c.method === "POST")!.body).toEqual({ name: "客服主管", permissions: ["cs:case"] });
  });

  it("审计日志按动作筛选", async () => {
    serve({ path: "/api/admin/v1/system/audit-logs", body: { items: [{ id: "1", accountId: "7", action: "system:account:create", targetType: "ADMIN_ACCOUNT", targetId: "11", detail: { roleIds: [2] }, createdAt: "2026-11-09T00:00:00Z" }], total: 1, page: 1, size: 50 } });
    renderPage(<AuditPage />);
    // 动作显示“说明（原码）”，原码留给筛选（变更 iteration-5 #758）
    expect(await screen.findByText("员工账号：新建（system:account:create）")).toBeTruthy();
    // 对象类型显示中文名（UAT 复核，变更 iteration-5 #762）
    expect(screen.getByText("员工账号 11")).toBeTruthy();
    fireEvent.change(screen.getByLabelText("按动作筛选"), { target: { value: "system:role:save" } });
    fireEvent.keyDown(screen.getByLabelText("按动作筛选"), { key: "Enter", code: "Enter" });
    await waitFor(() => expect(calls.some((c) => c.path.includes("action=system%3Arole%3Asave"))).toBe(true));
  });

  it("passport mode: staff accounts and roles point to the Passport console", async () => {
    serve({ path: "/api/admin/v1/auth/config", body: { mode: "PASSPORT", breakGlass: false, consoleUrl: "https://passport.example.test/" } });
    renderPage(<AccountsPage />);
    expect(await screen.findByText("员工账号已迁到 Passport 管理")).toBeTruthy();
    expect(screen.getByRole("link", { name: /前往 Passport 管理/ }).getAttribute("href")).toBe("https://passport.example.test/apps/shopping/members");
    expect(screen.queryByRole("button", { name: "新建员工" })).toBeNull();
    expect(calls.some((c) => c.path.startsWith("/api/admin/v1/system/accounts"))).toBe(false);
    cleanup();
    renderPage(<RolesPage />);
    expect(await screen.findByText("角色与权限已迁到 Passport 管理")).toBeTruthy();
    expect(screen.getByRole("link", { name: /前往 Passport 管理/ }).getAttribute("href")).toBe("https://passport.example.test/apps/shopping/roles");
    expect(screen.queryByRole("button", { name: "新建角色" })).toBeNull();
  });

  it("passport mode: break-glass accounts can be listed and reset (I5)", async () => {
    serve(
      { path: "/api/admin/v1/auth/config", body: { mode: "PASSPORT", breakGlass: true, consoleUrl: "https://passport.example.test/" } },
      { path: "/api/admin/v1/session", body: { staffId: "1", displayName: "BG Ann", permissions: ["*"], breakGlass: true, authMode: "LOCAL" } },
      { method: "POST", path: "/api/admin/v1/system/accounts/21/reset", body: { accountId: "21", initialPassword: "BG-Reset-789" } },
      {
        path: "/api/admin/v1/system/accounts/break-glass",
        body: [{ accountId: "21", loginEmail: "bg@example.test", name: "Keeper", status: "ACTIVE", mfaEnrolled: true, roles: [roles[0]] }],
      },
    );
    renderPage(<AccountsPage />);
    expect(await screen.findByText("员工账号已迁到 Passport 管理")).toBeTruthy();
    expect(await screen.findByText("应急账号")).toBeTruthy();
    expect(await screen.findByText("bg@example.test")).toBeTruthy();
    // 只有重置，没有新建、停用、改角色
    expect(screen.queryByRole("button", { name: "新建员工" })).toBeNull();
    expect(screen.queryByRole("button", { name: /停\s*用/ })).toBeNull();
    fireEvent.click(screen.getByRole("button", { name: /重\s*置/ }));
    fireEvent.click(await screen.findByRole("button", { name: /确\s*定|OK/ }));
    expect(await screen.findByText("BG-Reset-789")).toBeTruthy();
    expect(calls.some((c) => c.method === "POST" && c.path === "/api/admin/v1/system/accounts/21/reset")).toBe(true);
    expect(calls.some((c) => c.path.startsWith("/api/admin/v1/system/accounts?"))).toBe(false);
  });

  it("passport mode: no break-glass section without system:account", async () => {
    serve(
      { path: "/api/admin/v1/auth/config", body: { mode: "PASSPORT", breakGlass: false, consoleUrl: "https://passport.example.test/" } },
      { path: "/api/admin/v1/session", body: { staffId: "1", displayName: "Ann", permissions: ["passport:members:manage"], breakGlass: false, authMode: "PASSPORT" } },
    );
    renderPage(<AccountsPage />);
    expect(await screen.findByText("员工账号已迁到 Passport 管理")).toBeTruthy();
    await waitFor(() => expect(calls.some((c) => c.path === "/api/admin/v1/session")).toBe(true));
    expect(screen.queryByText("应急账号")).toBeNull();
    expect(calls.some((c) => c.path.startsWith("/api/admin/v1/system/accounts"))).toBe(false);
  });

  it("USER_MANAGED_BY_PASSPORT shows the managed-in-Passport message", async () => {
    serve(
      { method: "POST", path: "/api/admin/v1/system/accounts/11/disable", status: 409, body: { code: "USER_MANAGED_BY_PASSPORT", message: "Staff accounts and roles are managed in Passport. Make this change there." } },
      { path: "/api/admin/v1/system/accounts", body: accounts },
      { path: "/api/admin/v1/system/roles", body: roles },
    );
    renderPage(<AccountsPage />);
    fireEvent.click(await screen.findByRole("button", { name: /停\s*用/ }));
    fireEvent.click(await screen.findByRole("button", { name: /^OK$|确\s*定/ }));
    expect(await screen.findByText("员工账号与角色已迁到 Passport 管理，请在 Passport 中修改。")).toBeTruthy();
  });

  it("labels the passport sign-in audit actions", () => {
    expect(AUDIT_ACTION["system:auth:login"]).toBe("员工：经 Passport 登录");
    expect(AUDIT_ACTION["system:auth:logout"]).toBe("员工：退出登录");
    expect(AUDIT_ACTION["system:break-glass:login"]).toBe("员工：应急账号登录");
    expect(AUDIT_ACTION["system:account:sync"]).toBe("员工账号：从 Passport 同步");
    expect(AUDIT_ACTION["system:account:import"]).toBe("员工账号：迁移导入 Passport");
    expect(AUDIT_ACTION["system:account:mfa-clear"]).toBe("员工账号：清空本地二次验证");
  });
});
