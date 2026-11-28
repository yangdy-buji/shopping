import { cleanup, fireEvent, screen } from "@testing-library/react";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { browserNavigation, currentStaffAuthMode, setStaffAuthMode } from "@yuanyuan/api-client";
import { calls, renderPage, serve } from "../test-utils";
import { ChangePasswordPage } from "./ChangePasswordPage";
import { LoginPage } from "./LoginPage";

const session = { staffId: "1", displayName: "Admin", sellerId: "1", permissions: ["*"], mustChangePassword: false };
const CONFIG = "/api/admin/v1/auth/config";
const local = { path: CONFIG, body: { mode: "LOCAL", breakGlass: false } };
const passport = (breakGlass = false) => ({ path: CONFIG, body: { mode: "PASSPORT", breakGlass, consoleUrl: "https://passport.example.test" } });

describe("员工登录", () => {
  beforeEach(() => {
    calls.length = 0;
  });
  afterEach(() => {
    cleanup();
    vi.unstubAllGlobals();
  });

  it("首次登录：密码通过后扫码绑定 TOTP，绑定成功进入工作台", async () => {
    serve(
      { method: "POST", path: "/api/admin/v1/auth/login", body: { status: "MFA_ENROLL_REQUIRED", enrollToken: "t1", otpauthUri: "otpauth://totp/x?secret=ABC", totpSecret: "ABC" } },
      { method: "POST", path: "/api/admin/v1/auth/mfa/enroll", body: { status: "LOGGED_IN", session } },
      local,
    );
    renderPage(<LoginPage />, "/login", { "/": "dashboard" });
    fireEvent.change(await screen.findByLabelText("邮箱"), { target: { value: "admin@example.test" } });
    fireEvent.change(screen.getByLabelText("密码"), { target: { value: "Test-Admin-Password-1" } });
    fireEvent.click(screen.getByRole("button", { name: /登\s*录/ }));
    expect(await screen.findByText("ABC")).toBeTruthy();
    fireEvent.change(screen.getByLabelText("6 位验证码"), { target: { value: "123456" } });
    fireEvent.click(screen.getByRole("button", { name: "绑定并登录" }));
    expect(await screen.findByText("dashboard")).toBeTruthy();
    expect(calls.find((c) => c.path.endsWith("/mfa/enroll"))!.body).toEqual({ enrollToken: "t1", totp: "123456" });
  });

  it("初始密码登录后跳到修改密码；错误时显示后端文案", async () => {
    serve({ method: "POST", path: "/api/admin/v1/auth/login", status: 401, body: { code: "AUTH_LOGIN_FAILED", message: "Incorrect email, password or verification code." } }, local);
    renderPage(<LoginPage />, "/login", { "/account/password": "change password" });
    fireEvent.change(await screen.findByLabelText("邮箱"), { target: { value: "ops@example.test" } });
    fireEvent.change(screen.getByLabelText("密码"), { target: { value: "x" } });
    fireEvent.click(screen.getByRole("button", { name: /登\s*录/ }));
    expect(await screen.findByText(/Incorrect email/)).toBeTruthy();

    serve({ method: "POST", path: "/api/admin/v1/auth/login", body: { status: "LOGGED_IN", session: { ...session, mustChangePassword: true } } }, local);
    fireEvent.change(screen.getByLabelText("动态验证码（TOTP）"), { target: { value: "654321" } });
    fireEvent.click(screen.getByRole("button", { name: /登\s*录/ }));
    expect(await screen.findByText("change password")).toBeTruthy();
  });

  it("修改密码：两次输入一致才提交", async () => {
    serve({ method: "POST", path: "/api/admin/v1/auth/password", status: 204 }, { path: "/api/admin/v1/session", body: session });
    renderPage(<ChangePasswordPage />, "/account/password", { "/": "dashboard" });
    fireEvent.change(await screen.findByLabelText("当前密码"), { target: { value: "initial-pass" } });
    fireEvent.change(screen.getByLabelText("新密码"), { target: { value: "a-new-strong-password" } });
    fireEvent.change(screen.getByLabelText("确认新密码"), { target: { value: "different-password!" } });
    fireEvent.click(screen.getByRole("button", { name: /保\s*存/ }));
    expect(await screen.findByText("两次输入不一致")).toBeTruthy();
    fireEvent.change(screen.getByLabelText("确认新密码"), { target: { value: "a-new-strong-password" } });
    fireEvent.click(screen.getByRole("button", { name: /保\s*存/ }));
    expect(await screen.findByText("dashboard")).toBeTruthy();
    expect(calls.find((c) => c.path.endsWith("/auth/password"))!.body).toEqual({ currentPassword: "initial-pass", newPassword: "a-new-strong-password" });
  });

  it("passport mode shows single sign-on button", async () => {
    serve(passport());
    renderPage(<LoginPage />, "/login");
    const link = await screen.findByRole("link", { name: /使用 Passport 登录/ });
    expect(link.getAttribute("href")).toBe("/api/admin/v1/auth/passport/start?return=%2F");
    expect(screen.queryByLabelText("邮箱")).toBeNull();
    expect(screen.queryByText("应急登录")).toBeNull();
  });

  it("break-glass form only when enabled", async () => {
    serve(passport(true), { method: "POST", path: "/api/admin/v1/auth/login", body: { status: "LOGGED_IN", session: { ...session, breakGlass: true } } });
    renderPage(<LoginPage />, "/login", { "/": "dashboard" });
    expect(await screen.findByRole("link", { name: /使用 Passport 登录/ })).toBeTruthy();
    expect(screen.queryByLabelText("邮箱")).toBeNull();
    fireEvent.click(screen.getByText("应急登录"));
    fireEvent.change(await screen.findByLabelText("邮箱"), { target: { value: "bg@example.test" } });
    fireEvent.change(screen.getByLabelText("密码"), { target: { value: "Break-Glass-Password-1" } });
    fireEvent.change(screen.getByLabelText("动态验证码（TOTP）"), { target: { value: "123456" } });
    fireEvent.click(screen.getByRole("button", { name: /^登\s*录$/ }));
    expect(await screen.findByText("dashboard")).toBeTruthy();
  });

  it("LOCAL mode keeps the local form without the passport button", async () => {
    serve(local);
    renderPage(<LoginPage />, "/login");
    expect(await screen.findByLabelText("邮箱")).toBeTruthy();
    expect(screen.queryByRole("link", { name: /使用 Passport 登录/ })).toBeNull();
  });

  it("config failure shows an error with retry instead of the local form", async () => {
    serve({ path: CONFIG, status: 503, body: { code: "COMMON_INTERNAL", message: "down" } });
    renderPage(<LoginPage />, "/login");
    expect(await screen.findByText("无法获取登录方式，请检查网络后重试。")).toBeTruthy();
    expect(screen.queryByLabelText("邮箱")).toBeNull();
    expect(screen.queryByRole("link", { name: /使用 Passport 登录/ })).toBeNull();
    serve(passport());
    fireEvent.click(screen.getByRole("button", { name: /重\s*试/ }));
    expect(await screen.findByRole("link", { name: /使用 Passport 登录/ })).toBeTruthy();
  });

  it("rate-limited start shows message", async () => {
    serve(passport());
    renderPage(<LoginPage />, "/login?error=rate_limited");
    expect(await screen.findByText("登录尝试过于频繁，请稍后再试。")).toBeTruthy();
  });

  it("error query shows message", async () => {
    serve(passport());
    renderPage(<LoginPage />, "/login?error=session_revoked");
    expect(await screen.findByText("登录期间你的账号或权限发生了变化，请重新登录。")).toBeTruthy();
    cleanup();
    renderPage(<LoginPage />, "/login?error=not_member");
    expect(
      await screen.findByText("你当前登录的 Passport 账号没有本管理后台的访问权限。请联系管理员开通，或在 Passport 退出后换有权限的账号登录。"),
    ).toBeTruthy();
    // 无权时给出去 Passport 退出、换账号的入口（否则再点登录会被同一 Passport 会话再次拒绝）
    expect(screen.getByRole("link", { name: /前往 Passport 切换账号/ }).getAttribute("href")).toBe("https://passport.example.test/login");
    cleanup();
    renderPage(<LoginPage />, "/login?error=something_else");
    expect(await screen.findByText("登录失败，请重新登录。")).toBeTruthy();
  });

  it("passport mode: change password points to the Passport security page", async () => {
    serve(passport(), { path: "/api/admin/v1/session", body: { ...session, authMode: "PASSPORT" } });
    renderPage(<ChangePasswordPage />, "/account/password");
    const link = await screen.findByRole("link", { name: /前往 Passport 账号安全/ });
    expect(link.getAttribute("href")).toBe("https://passport.example.test/login");
    expect(screen.queryByLabelText("当前密码")).toBeNull();
  });

  it("passport mode: break-glass sessions still change the local password", async () => {
    serve(passport(true), { path: "/api/admin/v1/session", body: { ...session, breakGlass: true, authMode: "LOCAL" } });
    renderPage(<ChangePasswordPage />, "/account/password");
    expect(await screen.findByLabelText("当前密码")).toBeTruthy();
  });
});

describe("Passport 登录跳转", () => {
  afterEach(() => {
    cleanup();
    setStaffAuthMode("LOCAL");
    vi.restoreAllMocks();
    vi.unstubAllGlobals();
  });

  it("loading the passport config switches 401 handling to the passport start", async () => {
    const assign = vi.spyOn(browserNavigation, "assign").mockImplementation(() => undefined);
    serve(passport());
    renderPage(<LoginPage />, "/login");
    await screen.findByRole("link", { name: /使用 Passport 登录/ });
    expect(currentStaffAuthMode()).toBe("PASSPORT");
    expect(assign).not.toHaveBeenCalled();
  });
});
