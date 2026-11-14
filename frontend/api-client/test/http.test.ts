import { afterEach, describe, expect, it, vi } from "vitest";
import { ApiError, formatMoney, readCookie, request } from "../src";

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
