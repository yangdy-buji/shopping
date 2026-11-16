import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { ApiError, browserNavigation, passportStartUrl, redirectToPassportSignIn, request, setStaffAuthMode } from "../src";

/** 员工经 Passport 登录（变更 5-#785，计划 Task 9）：PASSPORT 模式下管理后台接口 401 直接跳 Passport 登录。 */
function stubPage(pathname: string, search = "") {
  const store = new Map<string, string>();
  vi.stubGlobal("location", { pathname, search });
  vi.stubGlobal("sessionStorage", {
    getItem: (k: string) => store.get(k) ?? null,
    setItem: (k: string, v: string) => void store.set(k, v),
    removeItem: (k: string) => void store.delete(k),
  });
  return store;
}

function respond401() {
  vi.stubGlobal(
    "fetch",
    vi.fn(async () => new Response(JSON.stringify({ code: "AUTH_UNAUTHENTICATED", message: "Sign in" }), { status: 401 })),
  );
}

describe("staff 401 handling", () => {
  let assign: ReturnType<typeof vi.spyOn>;
  beforeEach(() => {
    assign = vi.spyOn(browserNavigation, "assign").mockImplementation(() => undefined);
  });
  afterEach(() => {
    setStaffAuthMode("LOCAL");
    vi.restoreAllMocks();
    vi.unstubAllGlobals();
  });

  it("401 redirects to start with return path", async () => {
    stubPage("/payment/ops", "?status=FAILED");
    setStaffAuthMode("PASSPORT");
    respond401();
    await expect(request("/api/admin/v1/session")).rejects.toBeInstanceOf(ApiError);
    expect(assign).toHaveBeenCalledWith("/api/admin/v1/auth/passport/start?return=%2Fpayment%2Fops%3Fstatus%3DFAILED");
  });

  it("LOCAL mode keeps the 401 for the caller to handle", async () => {
    stubPage("/orders");
    respond401();
    await expect(request("/api/admin/v1/session")).rejects.toBeInstanceOf(ApiError);
    setStaffAuthMode("LOCAL");
    await expect(request("/api/admin/v1/orders")).rejects.toBeInstanceOf(ApiError);
    expect(assign).not.toHaveBeenCalled();
  });

  it("does not redirect for buyer calls, auth endpoints or on the login page", async () => {
    setStaffAuthMode("PASSPORT");
    respond401();
    stubPage("/orders");
    await request("/api/buyer/v1/cart").catch(() => undefined);
    await request("/api/admin/v1/auth/config").catch(() => undefined);
    await request("/api/admin/v1/auth/login", { method: "POST", body: {} }).catch(() => undefined);
    stubPage("/login", "?error=token_invalid");
    await request("/api/admin/v1/session").catch(() => undefined);
    expect(assign).not.toHaveBeenCalled();
  });

  it("redirects once for concurrent 401s and not again right after a sign-in round trip", async () => {
    stubPage("/");
    setStaffAuthMode("PASSPORT");
    respond401();
    await Promise.all([request("/api/admin/v1/session"), request("/api/admin/v1/dashboard")].map((p) => p.catch(() => undefined)));
    expect(assign).toHaveBeenCalledTimes(1);
    // 页面重新加载（模块状态清空）后 10 秒内又 401：不再跳，交给调用方去登录页，避免循环
    setStaffAuthMode("PASSPORT");
    expect(redirectToPassportSignIn("/")).toBe(false);
    expect(assign).toHaveBeenCalledTimes(1);
  });

  it("builds the start url with an encoded return path", () => {
    expect(passportStartUrl("/a?b=1&c=2")).toBe("/api/admin/v1/auth/passport/start?return=%2Fa%3Fb%3D1%26c%3D2");
  });
});
