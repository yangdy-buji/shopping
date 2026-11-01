import { QueryClient, QueryClientProvider } from "@tanstack/react-query";
import { cleanup, render, screen } from "@testing-library/react";
import { afterEach, describe, expect, it, vi } from "vitest";
import { MemoryRouter, Route, Routes } from "react-router";
import { AdminLayout } from "./AdminLayout";

function respond(status: number, body: unknown) {
  vi.stubGlobal(
    "fetch",
    vi.fn().mockResolvedValue(
      new Response(JSON.stringify(body), { status, headers: { "content-type": "application/json" } }),
    ),
  );
}

function renderAt(path: string) {
  const client = new QueryClient({ defaultOptions: { queries: { retry: false } } });
  return render(
    <QueryClientProvider client={client}>
      <MemoryRouter initialEntries={[path]}>
        <Routes>
          <Route path="/login" element={<p>login page</p>} />
          <Route path="/" element={<AdminLayout />}>
            <Route index element={<p>dashboard</p>} />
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

  it("未登录跳转登录页", async () => {
    respond(401, { code: "AUTH_UNAUTHENTICATED", message: "Sign in" });
    renderAt("/");
    expect(await screen.findByText("login page")).toBeTruthy();
  });

  it("其他错误展示追踪号", async () => {
    respond(500, { code: "COMMON_INTERNAL", message: "内部错误", traceId: "t-9" });
    renderAt("/");
    expect(await screen.findByText(/追踪号 t-9/)).toBeTruthy();
  });
});
