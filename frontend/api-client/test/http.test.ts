import { afterEach, describe, expect, it, vi } from "vitest";
import { ApiError, formatMoney, parseRetryAfter, readCookie, request } from "../src";

function mockFetch(status: number, body: unknown, contentType = "application/json") {
  const fn = vi.fn(async () =>
    new Response(typeof body === "string" ? body : JSON.stringify(body), {
      status,
      headers: { "Content-Type": contentType },
    }),
  );
  vi.stubGlobal("fetch", fn);
  return fn;
}

afterEach(() => vi.unstubAllGlobals());

describe("request", () => {
  it("defaults to same-origin cookies but lets server-side callers omit them", async () => {
    const fn = mockFetch(200, {});
    await request("/a");
    await request("/b", { credentials: "omit" });
    const calls = fn.mock.calls as unknown as [string, RequestInit][];
    expect(calls[0][1].credentials).toBe("include");
    expect(calls[1][1].credentials).toBe("omit");
  });

  it("sends the page language as Accept-Language unless the caller set one", async () => {
    const fn = mockFetch(200, {});
    await request("/no-document");
    vi.stubGlobal("document", { cookie: "", documentElement: { lang: "zh-CN" } });
    await request("/page-lang");
    await request("/explicit", { headers: { "Accept-Language": "en-US" } });
    vi.stubGlobal("document", { cookie: "", documentElement: { lang: "" } });
    await request("/no-lang");
    const headers = (fn.mock.calls as unknown as [string, RequestInit][]).map(([, init]) => new Headers(init.headers).get("Accept-Language"));
    expect(headers).toEqual([null, "zh-CN", "en-US", null]);
  });

  it("treats 200 with an empty body as success (Spring void endpoints)", async () => {
    mockFetch(200, "");
    await expect(request("/favorites/1", { method: "PUT" })).resolves.toBeUndefined();
  });

  it("retries once when the first unsafe request had no XSRF cookie yet", async () => {
    let calls = 0;
    const cookie = { value: "" };
    vi.stubGlobal("document", { get cookie() { return cookie.value; } });
    vi.stubGlobal(
      "fetch",
      vi.fn(async (_url: string, init: RequestInit) => {
        calls++;
        if (calls === 1) {
          cookie.value = "XSRF-TOKEN=t1"; // 后端在 403 响应中下发了 Cookie
          return new Response(JSON.stringify({ code: "COMMON_FORBIDDEN", message: "expired" }), { status: 403 });
        }
        expect(new Headers(init.headers).get("X-XSRF-TOKEN")).toBe("t1");
        return new Response(JSON.stringify({ ok: true }), { status: 200, headers: { "Content-Type": "application/json" } });
      }),
    );
    await expect(request("/api/admin/v1/auth/login", { method: "POST", body: {} })).resolves.toEqual({ ok: true });
    expect(calls).toBe(2);
  });

  it("does not retry a 403 when a token was already present", async () => {
    vi.stubGlobal("document", { cookie: "XSRF-TOKEN=t0" });
    const fn = mockFetch(403, { code: "COMMON_FORBIDDEN", message: "no" });
    await expect(request("/x", { method: "POST" })).rejects.toBeInstanceOf(ApiError);
    expect(fn).toHaveBeenCalledTimes(1);
  });

  it("returns parsed JSON on success", async () => {
    mockFetch(200, { ok: true });
    await expect(request("/api/buyer/v1/x")).resolves.toEqual({ ok: true });
  });

  it("throws ApiError with code, message and traceId", async () => {
    mockFetch(422, { code: "TRADE_PRICE_CHANGED", message: "Prices have changed.", traceId: "abc" });
    const err = await request("/x", { method: "POST" }).catch((e) => e);
    expect(err).toBeInstanceOf(ApiError);
    expect(err.status).toBe(422);
    expect(err.code).toBe("TRADE_PRICE_CHANGED");
    expect(err.traceId).toBe("abc");
  });

  it("falls back for non-JSON error responses", async () => {
    mockFetch(502, "<html>Bad gateway</html>", "text/html");
    const err = await request("/x").catch((e) => e);
    expect(err.code).toBe("COMMON_INTERNAL");
  });

  it("maps network failures", async () => {
    vi.stubGlobal("fetch", vi.fn(async () => Promise.reject(new TypeError("Failed to fetch"))));
    const err = await request("/x").catch((e) => e);
    expect(err.code).toBe("COMMON_NETWORK");
  });

  it("兜底文案按请求语言：管理后台（zh-CN）中文，其他英文", async () => {
    mockFetch(502, "<html>Bad gateway</html>", "text/html");
    expect((await request("/x").catch((e) => e)).message).toBe("Something went wrong. Please try again later.");
    vi.stubGlobal("document", { cookie: "", documentElement: { lang: "zh-CN" } });
    mockFetch(502, "<html>Bad gateway</html>", "text/html");
    expect((await request("/x").catch((e) => e)).message).toBe("系统异常，请稍后再试。");
    vi.stubGlobal("fetch", vi.fn(async () => Promise.reject(new TypeError("Failed to fetch"))));
    expect((await request("/x").catch((e) => e)).message).toBe("网络异常，请检查网络后重试。");
    const en = await request("/x", { headers: { "Accept-Language": "en-US" } }).catch((e) => e);
    expect(en.message).toBe("Network error. Please check your connection and try again.");
  });

  it("sends XSRF and Idempotency-Key only on unsafe methods", async () => {
    vi.stubGlobal("document", { cookie: "a=1; XSRF-TOKEN=tok%3D" });
    const fn = mockFetch(200, {});
    await request("/x", { method: "POST", body: { a: 1 }, idempotencyKey: "key-12345678" });
    const headers = (fn.mock.calls[0] as unknown as [string, RequestInit])[1].headers as Headers;
    expect(headers.get("X-XSRF-TOKEN")).toBe("tok=");
    expect(headers.get("Idempotency-Key")).toBe("key-12345678");

    await request("/x");
    const getHeaders = (fn.mock.calls[1] as unknown as [string, RequestInit])[1].headers as Headers;
    expect(getHeaders.get("X-XSRF-TOKEN")).toBeNull();
  });

  it("exposes field errors", () => {
    const e = new ApiError(400, {
      code: "COMMON_INVALID_ARGUMENT",
      message: "Some fields are invalid.",
      details: { fields: [{ field: "email", message: "must be a valid email" }] },
    });
    expect(e.fieldErrors).toEqual({ email: "must be a valid email" });
  });
});

describe("request：超时、非 JSON 成功响应、Retry-After（review 2026-12-19 U-04）", () => {
  /** 不返回的 fetch：只在 signal 取消时拒绝。 */
  function hangingFetch() {
    const fn = vi.fn(
      (_url: string, init: RequestInit) =>
        new Promise<Response>((_resolve, reject) => {
          const signal = init.signal;
          if (!signal) return;
          if (signal.aborted) reject(signal.reason);
          else signal.addEventListener("abort", () => reject(signal.reason), { once: true });
        }),
    );
    vi.stubGlobal("fetch", fn);
    return fn;
  }
  const signalOf = (fn: ReturnType<typeof vi.fn>, i = 0) => (fn.mock.calls[i] as unknown as [string, RequestInit])[1].signal;

  it("浏览器里默认带超时 signal，服务端渲染（没有 document）缺省不带；超时抛与断网一致的 COMMON_NETWORK", async () => {
    const ok = mockFetch(200, {});
    await request("/server");
    await request("/server-explicit", { timeoutMs: 5000 });
    vi.stubGlobal("document", { cookie: "", documentElement: { lang: "" } });
    await request("/browser");
    expect(signalOf(ok, 0)).toBeUndefined();
    expect(signalOf(ok, 1)).toBeInstanceOf(AbortSignal);
    expect(signalOf(ok, 2)).toBeInstanceOf(AbortSignal);

    hangingFetch();
    const err = await request("/slow", { timeoutMs: 20 }).catch((e) => e);
    expect(err).toBeInstanceOf(ApiError);
    expect(err.status).toBe(0);
    expect(err.code).toBe("COMMON_NETWORK");
  });

  it("timeoutMs 传 0 或 null 关闭超时：不带 signal，调用方的 signal 原样传下去", async () => {
    const fn = mockFetch(200, {});
    await request("/a", { timeoutMs: 0 });
    await request("/b", { timeoutMs: null });
    const controller = new AbortController();
    await request("/c", { timeoutMs: 0, signal: controller.signal });
    expect(signalOf(fn, 0)).toBeUndefined();
    expect(signalOf(fn, 1)).toBeUndefined();
    expect(signalOf(fn, 2)).toBe(controller.signal);
  });

  it("调用方的 signal 与超时合并：调用方取消即中止", async () => {
    hangingFetch();
    const controller = new AbortController();
    const pending = request("/x", { signal: controller.signal, timeoutMs: 60_000 }).catch((e) => e);
    controller.abort();
    expect((await pending).code).toBe("COMMON_NETWORK");
  });

  it("没有 AbortSignal.any 的旧浏览器：回退路径同样支持超时与调用方取消", async () => {
    const any = AbortSignal.any;
    const timeout = AbortSignal.timeout;
    // @ts-expect-error 模拟旧浏览器
    AbortSignal.any = undefined;
    // @ts-expect-error 模拟旧浏览器
    AbortSignal.timeout = undefined;
    try {
      hangingFetch();
      expect((await request("/slow", { timeoutMs: 20 }).catch((e) => e)).code).toBe("COMMON_NETWORK");
      const controller = new AbortController();
      const pending = request("/x", { signal: controller.signal, timeoutMs: 60_000 }).catch((e) => e);
      controller.abort();
      expect((await pending).code).toBe("COMMON_NETWORK");
      const aborted = new AbortController();
      aborted.abort();
      expect((await request("/y", { signal: aborted.signal, timeoutMs: 60_000 }).catch((e) => e)).code).toBe("COMMON_NETWORK");
    } finally {
      AbortSignal.any = any;
      AbortSignal.timeout = timeout;
    }
  });

  it("成功状态码但响应体不是 JSON：抛 ApiError（兜底文案），不抛 SyntaxError", async () => {
    mockFetch(200, "<html>captive portal</html>", "text/html");
    const err = await request("/x").catch((e) => e);
    expect(err).toBeInstanceOf(ApiError);
    expect(err).not.toBeInstanceOf(SyntaxError);
    expect(err.status).toBe(200);
    expect(err.code).toBe("COMMON_INTERNAL");
    expect(err.message).toBe("Something went wrong. Please try again later.");
    mockFetch(200, "<html>", "text/html");
    const zh = await request("/x", { headers: { "Accept-Language": "zh-CN" } }).catch((e) => e);
    expect(zh.message).toBe("系统异常，请稍后再试。");
  });

  it("读响应体途中失败按网络错误", async () => {
    vi.stubGlobal(
      "fetch",
      vi.fn(async () => ({ ok: true, status: 200, headers: new Headers(), text: async () => Promise.reject(new TypeError("terminated")) })),
    );
    expect((await request("/x").catch((e) => e)).code).toBe("COMMON_NETWORK");
  });

  function mockStatus(status: number, body: unknown, headers: Record<string, string>) {
    vi.stubGlobal(
      "fetch",
      vi.fn(async () => new Response(typeof body === "string" ? body : JSON.stringify(body), { status, headers })),
    );
  }

  it("429：retryAfterSeconds 取 Retry-After 的秒数", async () => {
    mockStatus(429, { code: "COMMON_RATE_LIMITED", message: "Too many requests." }, { "Retry-After": "42" });
    const err = await request("/x").catch((e) => e);
    expect(err.status).toBe(429);
    expect(err.code).toBe("COMMON_RATE_LIMITED");
    expect(err.retryAfterSeconds).toBe(42);
  });

  it("429：Retry-After 为 HTTP 日期时换算成秒；网关页（非 JSON）也带上", async () => {
    const at = new Date(Date.now() + 90_000).toUTCString();
    mockStatus(429, "<html>slow down</html>", { "Retry-After": at });
    const err = await request("/x").catch((e) => e);
    expect(err.code).toBe("COMMON_INTERNAL");
    expect(err.retryAfterSeconds).toBeGreaterThan(85);
    expect(err.retryAfterSeconds).toBeLessThanOrEqual(90);
  });

  it("Retry-After 没有或解析不了为 undefined；非 429 不解析", async () => {
    mockStatus(429, { code: "COMMON_RATE_LIMITED", message: "x" }, {});
    expect((await request("/x").catch((e) => e)).retryAfterSeconds).toBeUndefined();
    mockStatus(429, { code: "COMMON_RATE_LIMITED", message: "x" }, { "Retry-After": "soon" });
    expect((await request("/x").catch((e) => e)).retryAfterSeconds).toBeUndefined();
    mockStatus(503, { code: "COMMON_UNAVAILABLE", message: "x" }, { "Retry-After": "5" });
    expect((await request("/x").catch((e) => e)).retryAfterSeconds).toBeUndefined();
  });

  it("parseRetryAfter：秒数、HTTP 日期、过去的日期与无效值", () => {
    const now = Date.UTC(2026, 11, 19, 0, 0, 0);
    expect(parseRetryAfter("0")).toBe(0);
    expect(parseRetryAfter(" 120 ")).toBe(120);
    expect(parseRetryAfter("Sat, 19 Dec 2026 00:01:00 GMT", now)).toBe(60);
    expect(parseRetryAfter("Fri, 18 Dec 2026 00:00:00 GMT", now)).toBe(0);
    expect(parseRetryAfter("-3")).toBeUndefined();
    expect(parseRetryAfter("1.5")).toBeUndefined();
    expect(parseRetryAfter("")).toBeUndefined();
    expect(parseRetryAfter(null)).toBeUndefined();
  });

  it("426（客户端版本过低）照常变成 ApiError：status 426、code 取响应体", async () => {
    mockStatus(426, { code: "COMMON_CLIENT_UPGRADE_REQUIRED", message: "Please update the app.", details: { minVersion: "2.0.0" } }, {});
    const err = await request("/x").catch((e) => e);
    expect(err).toBeInstanceOf(ApiError);
    expect(err.status).toBe(426);
    expect(err.code).toBe("COMMON_CLIENT_UPGRADE_REQUIRED");
    expect(err.details).toEqual({ minVersion: "2.0.0" });
  });
});

describe("helpers", () => {
  it("reads cookies", () => {
    expect(readCookie("b", "a=1; b=two")).toBe("two");
    expect(readCookie("c", "a=1")).toBeUndefined();
  });

  it("formats money from strings without float drift", () => {
    expect(formatMoney({ amount: "19.99", currency: "USD" })).toBe("$19.99");
    expect(formatMoney({ amount: "1234567.10", currency: "USD" })).toBe("$1,234,567.10");
  });
});
