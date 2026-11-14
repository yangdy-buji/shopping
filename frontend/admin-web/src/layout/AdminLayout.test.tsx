import { QueryClient, QueryClientProvider } from "@tanstack/react-query";
import { cleanup, fireEvent, render, screen } from "@testing-library/react";
import { afterEach, describe, expect, it, vi } from "vitest";
import { MemoryRouter, Route, Routes, useLocation } from "react-router";
import { AdminLayout } from "./AdminLayout";

function respond(status: number, body: unknown) {
  vi.stubGlobal(
    "fetch",
    vi.fn().mockResolvedValue(
      new Response(JSON.stringify(body), { status, headers: { "content-type": "application/json" } }),
    ),
  );
}

function LoginProbe() {
  const from = (useLocation().state as { from?: string } | null)?.from;
  return (
    <>
      <p>login page</p>
      <p>from {from}</p>
    </>
  );
}

function renderAt(path: string) {
  const client = new QueryClient({ defaultOptions: { queries: { retry: false } } });
  return render(
    <QueryClientProvider client={client}>
      <MemoryRouter initialEntries={[path]}>
        <Routes>
          <Route path="/login" element={<LoginProbe />} />
          <Route path="/account/password" element={<p>change password</p>} />
          <Route path="/" element={<AdminLayout />}>
            <Route index element={<p>dashboard</p>} />
            <Route path="payment/ops" element={<p>ops</p>} />
          </Route>
        </Routes>
      </MemoryRouter>
    </QueryClientProvider>,
  );
}

describe("AdminLayout", () => {
  afterEach(() => {
    cleanup();
    vi.unstubAllGlobals();
  });

  it("按权限点生成菜单并显示员工名", async () => {
    respond(200, { staffId: "1", displayName: "Ops Ann", roles: ["ops"], permissions: ["trade:order:read"] });
    renderAt("/");
    expect(await screen.findByText("Ops Ann")).toBeTruthy();
    expect(screen.getByText("dashboard")).toBeTruthy();
    expect(screen.getByText("交易")).toBeTruthy();
  });

  it("侧栏显示 VS Mall 品牌区，收起后只留标志", async () => {
    respond(200, { staffId: "1", displayName: "Ops Ann", roles: ["ops"], permissions: ["trade:order:read"] });
    const { container } = renderAt("/");
    expect(await screen.findByText("Ops Ann")).toBeTruthy();
    expect(screen.getByText(".cc")).toBeTruthy();
    expect(screen.getByText("管理后台")).toBeTruthy();
    fireEvent.click(container.querySelector(".ant-layout-sider-trigger")!);
    expect(screen.queryByText(".cc")).toBeNull();
    expect(container.querySelector(".ant-layout-sider svg")).toBeTruthy();
  });

  it("直接打开无权页面显示 403，不渲染页面（变更 iteration-5 #770）", async () => {
    respond(200, { staffId: "1", displayName: "CS Ann", roles: ["cs"], permissions: ["cs:case"] });
    renderAt("/payment/ops");
    expect(await screen.findByText("无权限")).toBeTruthy();
    expect(screen.queryByText("ops")).toBeNull();
  });

  it("有权限的页面照常渲染", async () => {
    respond(200, { staffId: "1", displayName: "Fin Ann", roles: ["finance"], permissions: ["payment:read"] });
    renderAt("/payment/ops");
    expect(await screen.findByText("ops")).toBeTruthy();
  });

  it("未登录跳转登录页", async () => {
    respond(401, { code: "AUTH_UNAUTHENTICATED", message: "Sign in" });
    renderAt("/");
    expect(await screen.findByText("login page")).toBeTruthy();
  });

  it("未登录打开深链：登录后回到原页面并保留查询串（UAT E24 邮件链接）", async () => {
    respond(401, { code: "AUTH_UNAUTHENTICATED", message: "Sign in" });
    renderAt("/payment/ops?status=FAILED&keyword=RF1");
    expect(await screen.findByText("from /payment/ops?status=FAILED&keyword=RF1")).toBeTruthy();
  });

  it("初始密码未修改时强制跳到修改密码；可退出登录", async () => {
    respond(200, { staffId: "1", displayName: "Ops Ann", roles: [], permissions: [], mustChangePassword: true });
    renderAt("/");
    expect(await screen.findByText("change password")).toBeTruthy();
  });

  it("退出登录回到登录页", async () => {
    vi.stubGlobal(
      "fetch",
      vi.fn(async (url: string) =>
        String(url).endsWith("/logout")
          ? new Response(null, { status: 204 })
          : new Response(JSON.stringify({ staffId: "1", displayName: "Ops Ann", permissions: ["*"] }), { status: 200, headers: { "content-type": "application/json" } }),
      ),
    );
    renderAt("/");
    fireEvent.click(await screen.findByRole("button", { name: /退\s*出/ }));
    expect(await screen.findByText("login page")).toBeTruthy();
  });

  it("其他错误展示追踪号", async () => {
    respond(500, { code: "COMMON_INTERNAL", message: "内部错误", traceId: "t-9" });
    renderAt("/");
    expect(await screen.findByText(/追踪号 t-9/)).toBeTruthy();
  });
});
