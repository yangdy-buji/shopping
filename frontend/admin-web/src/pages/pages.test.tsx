import { cleanup, render, screen } from "@testing-library/react";
import { afterEach, describe, expect, it, vi } from "vitest";
import { MemoryRouter } from "react-router";
import { DashboardPage } from "./DashboardPage";
import { LoginPage } from "./LoginPage";
import { renderPage, serve } from "../test-utils";
import { ForbiddenPage, NotFoundPage } from "./ResultPages";

describe("管理后台页面", () => {
  afterEach(() => {
    cleanup();
    vi.unstubAllGlobals();
  });

  it("登录页要求邮箱、密码与 TOTP", async () => {
    serve({ path: "/api/admin/v1/auth/config", body: { mode: "LOCAL", breakGlass: false } });
    renderPage(<LoginPage />, "/login");
    expect(await screen.findByLabelText("邮箱")).toBeTruthy();
    expect(screen.getByLabelText("密码")).toBeTruthy();
    expect(screen.getByLabelText("动态验证码（TOTP）").getAttribute("autocomplete")).toBe("one-time-code");
  });

  it("工作台与结果页", () => {
    render(
      <MemoryRouter>
        <DashboardPage />
        <ForbiddenPage />
        <NotFoundPage />
      </MemoryRouter>,
    );
    expect(screen.getByText("工作台")).toBeTruthy();
    expect(screen.getByText("无权限")).toBeTruthy();
    expect(screen.getByRole("link").getAttribute("href")).toBe("/");
  });
});
