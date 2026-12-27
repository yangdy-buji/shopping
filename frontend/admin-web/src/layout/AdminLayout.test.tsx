import { QueryClient, QueryClientProvider } from "@tanstack/react-query";
import { cleanup, fireEvent, render, screen, waitFor } from "@testing-library/react";
import { afterEach, describe, expect, it, vi } from "vitest";
import { MemoryRouter, Route, Routes, useLocation } from "react-router";
import { browserNavigation, currentStaffAuthMode, setStaffAuthMode } from "@yuanyuan/api-client";
import { AdminLayout, SIDER_COLLAPSED_KEY } from "./AdminLayout";
import { MENU_MODE_KEY } from "../menuCompact";

function respond(status: number, body: unknown) {
  vi.stubGlobal(
    "fetch",
    // 每次调用给新的 Response（侧栏品牌区另取 /auth/config，同一响应体不能读两次）
    vi.fn(async () => new Response(JSON.stringify(body), { status, headers: { "content-type": "application/json" } })),
  );
}

const PASSPORT_CONFIG = { mode: "PASSPORT", breakGlass: true, consoleUrl: "https://passport.example.test" };

/** 按路径返回：/auth/config、/session 与其他接口分开给。 */
function routes(table: Record<string, [number, unknown]>) {
  const fn = vi.fn(async (url: string, init?: RequestInit) => {
    const key = `${init?.method ?? "GET"} ${String(url)}`;
    const hit = Object.entries(table).find(([k]) => key.startsWith(k));
    const [status, body] = hit ? hit[1] : [404, { code: "COMMON_NOT_FOUND", message: "Not found" }];
    return new Response(JSON.stringify(body), { status, headers: { "content-type": "application/json" } });
  });
  vi.stubGlobal("fetch", fn);
  return fn;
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
            <Route path="payment/ops/:id" element={<p>ops detail</p>} />
            <Route path="system/accounts" element={<p>accounts page</p>} />
          </Route>
        </Routes>
      </MemoryRouter>
    </QueryClientProvider>,
  );
}

describe("AdminLayout", () => {
  afterEach(() => {
    cleanup();
    setStaffAuthMode("LOCAL");
    sessionStorage.clear();
    localStorage.clear();
    window.history.replaceState({}, "", "/");
    vi.restoreAllMocks();
    vi.unstubAllGlobals();
  });

  it("按权限点生成菜单并显示员工名", async () => {
    respond(200, { staffId: "1", displayName: "Ops Ann", roles: ["ops"], permissions: ["trade:order:read"] });
    renderAt("/");
    expect(await screen.findByText("Ops Ann")).toBeTruthy();
    expect(screen.getByText("dashboard")).toBeTruthy();
    expect(screen.getByText("交易")).toBeTruthy();
  });

  it("侧栏显示品牌区，收起后只留标志", async () => {
    respond(200, { staffId: "1", displayName: "Ops Ann", roles: ["ops"], permissions: ["trade:order:read"] });
    const { container } = renderAt("/");
    expect(await screen.findByText("Ops Ann")).toBeTruthy();
    expect(screen.getByText(".com")).toBeTruthy();
    expect(screen.getByText("管理后台")).toBeTruthy();
    fireEvent.click(container.querySelector(".ant-layout-sider-trigger")!);
    expect(screen.queryByText(".com")).toBeNull();
    expect(container.querySelector(".ant-layout-sider svg")).toBeTruthy();
  });

  it("侧栏收起状态记在本浏览器，下次打开保持收起", async () => {
    respond(200, { staffId: "1", displayName: "Ops Ann", roles: ["ops"], permissions: ["trade:order:read"] });
    const first = renderAt("/");
    expect(await screen.findByText("Ops Ann")).toBeTruthy();
    fireEvent.click(first.container.querySelector(".ant-layout-sider-trigger")!);
    expect(localStorage.getItem(SIDER_COLLAPSED_KEY)).toBe("1");
    cleanup();
    respond(200, { staffId: "1", displayName: "Ops Ann", roles: ["ops"], permissions: ["trade:order:read"] });
    renderAt("/");
    expect(await screen.findByText("Ops Ann")).toBeTruthy();
    expect(screen.queryByText(".cc")).toBeNull();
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

  it("在线的坐席退出登录前先置离线；离线的不多发请求", async () => {
    const order: string[] = [];
    for (const [status, expected] of [
      ["ONLINE", ["PUT /api/admin/v1/chat/presence", "POST /api/admin/v1/auth/logout"]],
      ["OFFLINE", ["POST /api/admin/v1/auth/logout"]],
    ] as const) {
      order.length = 0;
      const fn = routes({
        "GET /api/admin/v1/auth/config": [200, { mode: "LOCAL" }],
        "GET /api/admin/v1/session": [200, { staffId: "1", displayName: "Li Lei", roles: [], permissions: ["chat:agent"], authMode: "LOCAL" }],
        "POST /api/admin/v1/chat/presence/heartbeat": [200, { enabled: true, status, serving: 0, capacity: 5 }],
        "GET /api/admin/v1/chat/desk": [200, { enabled: true }],
        "PUT /api/admin/v1/chat/presence": [200, { enabled: true, status: "OFFLINE", serving: 0, capacity: 5 }],
        "POST /api/admin/v1/auth/logout": [200, {}],
      });
      document.cookie = "XSRF-TOKEN=t";
      renderAt("/");
      expect(await screen.findByLabelText("接待状态")).toBeTruthy();
      fireEvent.click(screen.getByRole("button", { name: /退\s?出/ }));
      expect(await screen.findByText("login page")).toBeTruthy();
      for (const [url, init] of fn.mock.calls) {
        const key = `${init?.method ?? "GET"} ${String(url)}`;
        if (/^(PUT|POST) .*(chat\/presence|auth\/logout)$/.test(key)) order.push(key);
      }
      expect(order).toEqual(expected);
      cleanup();
    }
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

  it("break-glass banner", async () => {
    routes({
      "GET /api/admin/v1/auth/config": [200, PASSPORT_CONFIG],
      "GET /api/admin/v1/session": [200, { staffId: "1", displayName: "BG Ann", permissions: ["*"], breakGlass: true, authMode: "LOCAL" }],
    });
    renderAt("/");
    expect(await screen.findByText(/当前为应急账号登录/)).toBeTruthy();
    // 应急会话到期的 401 回本地登录页，不跳 Passport（应急登录本就是 Passport 不可用时用）
    await waitFor(() => expect(currentStaffAuthMode()).toBe("LOCAL"));
  });

  it("no banner for regular sessions", async () => {
    routes({
      "GET /api/admin/v1/auth/config": [200, PASSPORT_CONFIG],
      "GET /api/admin/v1/session": [200, { staffId: "1", displayName: "Ann", permissions: ["*"], breakGlass: false, authMode: "PASSPORT" }],
    });
    renderAt("/");
    expect(await screen.findByText("Ann")).toBeTruthy();
    expect(screen.queryByText(/当前为应急账号登录/)).toBeNull();
  });

  it("passport mode: 员工账号、角色与权限是站内菜单项（只读视图，变更 iteration-5 #803）", async () => {
    routes({
      "GET /api/admin/v1/auth/config": [200, PASSPORT_CONFIG],
      "GET /api/admin/v1/session": [200, { staffId: "1", displayName: "Ann", permissions: ["passport:members:manage", "passport:roles:manage"], authMode: "PASSPORT" }],
    });
    renderAt("/");
    fireEvent.click(await screen.findByText("系统设置"));
    expect(await screen.findByRole("menuitem", { name: "员工账号" })).toBeTruthy();
    expect(screen.getByRole("menuitem", { name: "角色与权限" })).toBeTruthy();
    expect(screen.queryByRole("link", { name: "员工账号" })).toBeNull();
  });

  it("侧栏按分组显示标题，无权的分组整组隐藏；收起后不显示分组标题（变更 iteration-5 #802）", async () => {
    respond(200, { staffId: "1", displayName: "Fin Ann", roles: ["finance"], permissions: ["payment:read", "settlement:read"] });
    const { container } = renderAt("/");
    expect(await screen.findByText("Fin Ann")).toBeTruthy();
    expect(screen.getByText("零售运营")).toBeTruthy();
    expect(screen.getByText("资金与风控")).toBeTruthy();
    expect(screen.queryByText("B2B 贸易")).toBeNull();
    expect(screen.queryByText("平台与系统")).toBeNull();
    fireEvent.click(container.querySelector(".ant-layout-sider-trigger")!);
    await waitFor(() => expect(screen.queryByText("资金与风控")).toBeNull());
    expect(screen.queryByText("零售运营")).toBeNull();
    expect(container.querySelector(".ant-menu-item-divider")).toBeTruthy();
  });

  it("打开详情页时展开所在子菜单并选中列表页", async () => {
    respond(200, { staffId: "1", displayName: "Fin Ann", roles: ["finance"], permissions: ["payment:read", "settlement:read"] });
    renderAt("/payment/ops/PAY-1");
    expect(await screen.findByText("Fin Ann")).toBeTruthy();
    const item = await screen.findByRole("menuitem", { name: "支付与退款" });
    expect(item.className).toContain("ant-menu-item-selected");
    // 资金与结算未展开：其子项不在文档里
    expect(screen.queryByRole("menuitem", { name: "账本查询" })).toBeNull();
  });

  it("passport logout goes to the Passport end-session url", async () => {
    const assign = vi.spyOn(browserNavigation, "assign").mockImplementation(() => undefined);
    const fn = routes({
      "GET /api/admin/v1/auth/config": [200, PASSPORT_CONFIG],
      "GET /api/admin/v1/session": [200, { staffId: "1", displayName: "Ann", permissions: ["*"], authMode: "PASSPORT" }],
      "POST /api/admin/v1/auth/passport/logout": [200, { endSessionUrl: "https://passport.example.test/oauth2/logout?x=1" }],
    });
    renderAt("/");
    fireEvent.click(await screen.findByRole("button", { name: /退\s*出/ }));
    await waitFor(() => expect(assign).toHaveBeenCalledWith("https://passport.example.test/oauth2/logout?x=1"));
    expect(fn.mock.calls.some(([u]) => String(u) === "/api/admin/v1/auth/logout")).toBe(false);
  });

  it("passport mode: unauthenticated visit goes to the Passport start with the deep link", async () => {
    const assign = vi.spyOn(browserNavigation, "assign").mockImplementation(() => undefined);
    routes({
      "GET /api/admin/v1/auth/config": [200, PASSPORT_CONFIG],
      "GET /api/admin/v1/session": [401, { code: "AUTH_UNAUTHENTICATED", message: "Sign in" }],
    });
    // 浏览器里路由地址即页面地址（接口层的 401 跳转取 window.location）
    window.history.replaceState({}, "", "/payment/ops?status=FAILED");
    renderAt("/payment/ops?status=FAILED");
    await waitFor(() =>
      expect(assign).toHaveBeenCalledWith("/api/admin/v1/auth/passport/start?return=%2Fpayment%2Fops%3Fstatus%3DFAILED"),
    );
    expect(assign).toHaveBeenCalledTimes(1);
    expect(screen.queryByText("login page")).toBeNull();
  });

  it("passport mode: break-glass sessions keep staff accounts in-app (I5)", async () => {
    routes({
      "GET /api/admin/v1/auth/config": [200, PASSPORT_CONFIG],
      "GET /api/admin/v1/session": [200, { staffId: "1", displayName: "BG Ann", permissions: ["system:account"], breakGlass: true, authMode: "LOCAL" }],
    });
    renderAt("/system/accounts");
    expect(await screen.findByText("accounts page")).toBeTruthy();
    expect(screen.queryByText("无权限")).toBeNull();
    fireEvent.click(await screen.findByText("系统设置"));
    // 站内菜单项（不是外链到 Passport 控制台）
    expect(await screen.findByRole("menuitem", { name: "员工账号" })).toBeTruthy();
    expect(screen.queryByRole("link", { name: "员工账号" })).toBeNull();
  });

  it("passport mode: /system/accounts is reachable with passport:members:manage", async () => {
    routes({
      "GET /api/admin/v1/auth/config": [200, PASSPORT_CONFIG],
      "GET /api/admin/v1/session": [200, { staffId: "1", displayName: "Ann", permissions: ["passport:members:manage"], authMode: "PASSPORT" }],
    });
    renderAt("/system/accounts");
    expect(await screen.findByText("accounts page")).toBeTruthy();
    expect(screen.queryByText("无权限")).toBeNull();
  });

  describe("精简版菜单（变更 iteration-5 #1059）", () => {
    const admin = { staffId: "1", displayName: "Ops Ann", roles: ["admin"], permissions: ["*"] };

    it("缺省标准版；切到精简版后记住选择，可切回", async () => {
      respond(200, admin);
      renderAt("/");
      expect(await screen.findByText("Ops Ann")).toBeTruthy();
      expect(screen.getByText("平台与系统")).toBeTruthy();
      fireEvent.click(screen.getByRole("radio", { name: "精简版" }));
      expect(screen.queryByText("平台与系统")).toBeNull();
      expect(screen.getByRole("menuitem", { name: /库存$/ })).toBeTruthy();
      expect(localStorage.getItem(MENU_MODE_KEY)).toBe("compact");
      cleanup();
      renderAt("/");
      expect(await screen.findByText("Ops Ann")).toBeTruthy();
      expect(screen.queryByText("平台与系统")).toBeNull();
      fireEvent.click(screen.getByRole("radio", { name: "标准版" }));
      expect(screen.getByText("平台与系统")).toBeTruthy();
      expect(localStorage.getItem(MENU_MODE_KEY)).toBe("standard");
    });

    it("精简版没列出的页面照常可打开，无权的仍是 403", async () => {
      localStorage.setItem(MENU_MODE_KEY, "compact");
      respond(200, admin);
      renderAt("/system/accounts");
      expect(await screen.findByText("accounts page")).toBeTruthy();
      cleanup();
      respond(200, { ...admin, permissions: ["trade:order:read"] });
      renderAt("/system/accounts");
      expect(await screen.findByText("无权限")).toBeTruthy();
    });

    it("没有可精简内容的岗位不显示切换，仍用标准版", async () => {
      localStorage.setItem(MENU_MODE_KEY, "compact");
      respond(200, { ...admin, permissions: ["b2b:listing"] });
      renderAt("/");
      expect(await screen.findByText("B2B 贸易")).toBeTruthy();
      expect(screen.queryByRole("radio", { name: "精简版" })).toBeNull();
      expect(localStorage.getItem(MENU_MODE_KEY)).toBe("compact");
    });
  });
});
