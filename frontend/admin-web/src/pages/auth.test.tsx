import { cleanup, fireEvent, screen } from "@testing-library/react";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { calls, renderPage, serve } from "../test-utils";
import { ChangePasswordPage } from "./ChangePasswordPage";
import { LoginPage } from "./LoginPage";

const session = { staffId: "1", displayName: "Admin", sellerId: "1", permissions: ["*"], mustChangePassword: false };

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
    );
    renderPage(<LoginPage />, "/login", { "/": "dashboard" });
    fireEvent.change(screen.getByLabelText("邮箱"), { target: { value: "admin@example.test" } });
    fireEvent.change(screen.getByLabelText("密码"), { target: { value: "Test-Admin-Password-1" } });
    fireEvent.click(screen.getByRole("button", { name: /登\s*录/ }));
    expect(await screen.findByText("ABC")).toBeTruthy();
    fireEvent.change(screen.getByLabelText("6 位验证码"), { target: { value: "123456" } });
    fireEvent.click(screen.getByRole("button", { name: "绑定并登录" }));
    expect(await screen.findByText("dashboard")).toBeTruthy();
    expect(calls.find((c) => c.path.endsWith("/mfa/enroll"))!.body).toEqual({ enrollToken: "t1", totp: "123456" });
  });

  it("初始密码登录后跳到修改密码；错误时显示后端文案", async () => {
    serve({ method: "POST", path: "/api/admin/v1/auth/login", status: 401, body: { code: "AUTH_LOGIN_FAILED", message: "Incorrect email, password or verification code." } });
    renderPage(<LoginPage />, "/login", { "/account/password": "change password" });
    fireEvent.change(screen.getByLabelText("邮箱"), { target: { value: "ops@example.test" } });
    fireEvent.change(screen.getByLabelText("密码"), { target: { value: "x" } });
    fireEvent.click(screen.getByRole("button", { name: /登\s*录/ }));
    expect(await screen.findByText(/Incorrect email/)).toBeTruthy();

    serve({ method: "POST", path: "/api/admin/v1/auth/login", body: { status: "LOGGED_IN", session: { ...session, mustChangePassword: true } } });
    fireEvent.change(screen.getByLabelText("动态验证码（TOTP）"), { target: { value: "654321" } });
    fireEvent.click(screen.getByRole("button", { name: /登\s*录/ }));
    expect(await screen.findByText("change password")).toBeTruthy();
  });

  it("修改密码：两次输入一致才提交", async () => {
    serve({ method: "POST", path: "/api/admin/v1/auth/password", status: 204 }, { path: "/api/admin/v1/session", body: session });
    renderPage(<ChangePasswordPage />, "/account/password", { "/": "dashboard" });
    fireEvent.change(screen.getByLabelText("当前密码"), { target: { value: "initial-pass" } });
    fireEvent.change(screen.getByLabelText("新密码"), { target: { value: "a-new-strong-password" } });
    fireEvent.change(screen.getByLabelText("确认新密码"), { target: { value: "different-password!" } });
    fireEvent.click(screen.getByRole("button", { name: /保\s*存/ }));
    expect(await screen.findByText("两次输入不一致")).toBeTruthy();
    fireEvent.change(screen.getByLabelText("确认新密码"), { target: { value: "a-new-strong-password" } });
    fireEvent.click(screen.getByRole("button", { name: /保\s*存/ }));
    expect(await screen.findByText("dashboard")).toBeTruthy();
    expect(calls.find((c) => c.path.endsWith("/auth/password"))!.body).toEqual({ currentPassword: "initial-pass", newPassword: "a-new-strong-password" });
  });
});
