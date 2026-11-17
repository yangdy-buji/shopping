import { NextRequest, type NextResponse } from "next/server";
import { afterEach, describe, expect, it, vi } from "vitest";
import { proxy } from "@/proxy";
import {
  ANON_COOKIE,
  TOUCHPOINT_PATH,
  isTrackablePageRequest,
  landingType,
  optedOut,
  sendTouchpoint,
  touchpointPayload,
  trackLanding,
  type TouchpointPayload,
} from "./attribution";

const UA = "Mozilla/5.0 (Macintosh; Intel Mac OS X 14_5) AppleWebKit/537.36 Chrome/130.0 Safari/537.36";
const AID = "abcdefghijklmnopqrstuvwx";

function req(path: string, headers: Record<string, string> = {}, cookies: Record<string, string> = {}) {
  const h = new Headers({ "user-agent": UA, ...headers });
  const cookieHeader = Object.entries(cookies)
    .map(([k, v]) => `${k}=${v}`)
    .join("; ");
  if (cookieHeader) h.set("cookie", cookieHeader);
  return { method: "GET", url: "https://www.shop.test" + path, headers: h, cookie: (n: string) => cookies[n] };
}

function sender(result: { tracking: boolean; recorded: boolean } | null) {
  return vi.fn(async (_p: TouchpointPayload, _gpc: boolean) => result);
}

describe("落地触点：调用条件", () => {
  it("结算与支付路由不调用触点接口", async () => {
    for (const path of ["/checkout", "/checkout/abc?utm_source=pinterest", "/pay", "/pay/P123?utm_source=x"]) {
      const send = sender({ tracking: true, recorded: true });
      expect(await trackLanding(req(path), send)).toEqual({ type: "none" });
      expect(send).not.toHaveBeenCalled();
    }
  });

  it("API、预取（RSC）、HEAD、机器人不调用", () => {
    const h = new Headers({ "user-agent": UA });
    expect(isTrackablePageRequest("GET", "/api/buyer/v1/cart", h)).toBe(false);
    expect(isTrackablePageRequest("HEAD", "/", h)).toBe(false);
    expect(isTrackablePageRequest("GET", "/", new Headers({ "user-agent": UA, rsc: "1" }))).toBe(false);
    expect(isTrackablePageRequest("GET", "/", new Headers({ "user-agent": UA, "next-router-prefetch": "1" }))).toBe(false);
    expect(isTrackablePageRequest("GET", "/", new Headers({ "user-agent": "Pinterestbot/1.0" }))).toBe(false);
    expect(isTrackablePageRequest("GET", "/", new Headers({ "user-agent": "facebookexternalhit/1.1" }))).toBe(false);
    expect(isTrackablePageRequest("GET", "/", new Headers())).toBe(false);
    expect(isTrackablePageRequest("GET", "/p/x-1", h)).toBe(true);
  });

  it("新访客：调用并在后端允许追踪时下发 yy_aid", async () => {
    const send = sender({ tracking: true, recorded: true });
    const action = await trackLanding(req("/?utm_source=Pinterest&utm_medium=social&utm_campaign=bf2026_kitchen&utm_content=pv_8f3a2c"), send);
    expect(action.type).toBe("set");
    const payload = send.mock.calls[0][0];
    expect(payload.anonId).toMatch(/^[0-9a-f]{32}$/);
    expect(action).toEqual({ type: "set", anonId: payload.anonId });
    expect(payload).toMatchObject({
      utmSource: "Pinterest",
      utmMedium: "social",
      utmCampaign: "bf2026_kitchen",
      utmContent: "pv_8f3a2c",
      landingType: "HOME",
    });
  });

  it("后端不允许追踪（开关关闭或已退出）时不下发，已有的删除", async () => {
    expect(await trackLanding(req("/"), sender({ tracking: false, recorded: false }))).toEqual({ type: "none" });
    expect(
      await trackLanding(req("/?utm_source=x", {}, { [ANON_COOKIE]: AID }), sender({ tracking: false, recorded: false })),
    ).toEqual({ type: "clear" });
  });

  it("老访客没有 UTM、也不是外站来源：不调用", async () => {
    const send = sender({ tracking: true, recorded: true });
    expect(await trackLanding(req("/c/kitchen-1", { referer: "https://www.shop.test/" }, { [ANON_COOKIE]: AID }), send)).toEqual({
      type: "none",
    });
    expect(send).not.toHaveBeenCalled();
  });

  it("老访客来自外站：只转发来源主机，不下发新 Cookie", async () => {
    const send = sender({ tracking: true, recorded: true });
    const action = await trackLanding(
      req("/p/coolio-1?x=1", { referer: "https://l.instagram.com/?u=https%3A%2F%2Fwww.shop.test%2Fp" }, { [ANON_COOKIE]: AID }),
      send,
    );
    expect(action).toEqual({ type: "none" });
    expect(send.mock.calls[0][0]).toMatchObject({ anonId: AID, referrerHost: "l.instagram.com", landingType: "PRODUCT" });
  });

  it("已退出（同意 Cookie 分析为拒绝，或 Sec-GPC）：不调用，删除已有的 yy_aid", async () => {
    const send = sender({ tracking: true, recorded: true });
    const denied = encodeURIComponent("v=old-version&id=v-123456789&a=0&d=0&t=1");
    expect(await trackLanding(req("/?utm_source=x", {}, { yy_consent: denied, [ANON_COOKIE]: AID }), send)).toEqual({
      type: "clear",
    });
    expect(await trackLanding(req("/?utm_source=x", { "sec-gpc": "1" }), send)).toEqual({ type: "none" });
    expect(send).not.toHaveBeenCalled();
    expect(optedOut("", new Headers({ "sec-gpc": "1" }))).toBe(true);
    expect(optedOut("yy_consent=" + encodeURIComponent("v=x&id=v-1&a=1&d=0&t=1"), new Headers())).toBe(false);
  });

  it("CDN 缓存的类目页：新访客没有 UTM 与外站来源时不调用（保持可缓存），带 UTM 照常", async () => {
    const send = sender({ tracking: true, recorded: true });
    expect(await trackLanding(req("/c/kitchen-1"), send)).toEqual({ type: "none" });
    expect(send).not.toHaveBeenCalled();
    expect((await trackLanding(req("/c/kitchen-1?utm_source=pinterest"), send)).type).toBe("set");
  });

  it("落地类型与载荷", () => {
    expect(landingType("/")).toBe("HOME");
    expect(landingType("/p/a-1")).toBe("PRODUCT");
    expect(landingType("/c/b-2")).toBe("CATEGORY");
    expect(landingType("/help")).toBe("OTHER");
    expect(touchpointPayload(new URL("https://www.shop.test/help"), null, AID, false)).toBeNull();
    expect(touchpointPayload(new URL("https://www.shop.test/help"), "https://shop.test/", AID, false)).toBeNull();
  });
});

describe("落地触点：失败与超时不影响页面", () => {
  afterEach(() => vi.unstubAllGlobals());

  it("接口超时返回 null，不抛异常", async () => {
    const hang = vi.fn(
      (_url: string, init: RequestInit) =>
        new Promise<Response>((_resolve, reject) => {
          init.signal?.addEventListener("abort", () => reject(new Error("aborted")));
        }),
    );
    const started = Date.now();
    const r = await sendTouchpoint(
      { anonId: AID, landingType: "HOME", occurredAt: new Date().toISOString() },
      false,
      { baseUrl: "http://backend", timeoutMs: 50, fetchImpl: hang as unknown as typeof fetch },
    );
    expect(r).toBeNull();
    expect(Date.now() - started).toBeLessThan(1000);
    expect(String(hang.mock.calls[0][0])).toBe("http://backend" + TOUCHPOINT_PATH);
  });

  it("非 2xx 与网络错误返回 null", async () => {
    const bad = vi.fn().mockResolvedValue(new Response("{}", { status: 503 }));
    expect(
      await sendTouchpoint({ anonId: AID, landingType: "HOME", occurredAt: "" }, false, {
        fetchImpl: bad as unknown as typeof fetch,
      }),
    ).toBeNull();
    const boom = vi.fn().mockRejectedValue(new Error("ECONNREFUSED"));
    expect(
      await sendTouchpoint({ anonId: AID, landingType: "HOME", occurredAt: "" }, false, {
        fetchImpl: boom as unknown as typeof fetch,
      }),
    ).toBeNull();
  });

  it("proxy：触点接口超时，页面照常放行且不下发 Cookie", async () => {
    vi.stubGlobal(
      "fetch",
      vi.fn(
        (_url: string, init: RequestInit) =>
          new Promise<Response>((_resolve, reject) => {
            init.signal?.addEventListener("abort", () => reject(new Error("aborted")));
          }),
      ),
    );
    const res = (await proxy(
      new NextRequest(new URL("/help?utm_source=pinterest", "https://www.shop.test"), { headers: { "user-agent": UA } }),
    )) as NextResponse;
    expect(res.headers.get("x-middleware-next")).toBe("1");
    expect(res.cookies.get(ANON_COOKIE)).toBeUndefined();
  });

  it("proxy：新访客且后端允许追踪时下发 HttpOnly 的 yy_aid，响应不可缓存", async () => {
    const f = vi.fn().mockResolvedValue(
      new Response(JSON.stringify({ tracking: true, recorded: true }), {
        status: 200,
        headers: { "Content-Type": "application/json" },
      }),
    );
    vi.stubGlobal("fetch", f);
    const res = (await proxy(
      new NextRequest(new URL("/help?utm_source=pinterest", "https://www.shop.test"), { headers: { "user-agent": UA } }),
    )) as NextResponse;
    const c = res.cookies.get(ANON_COOKIE);
    expect(c?.value).toMatch(/^[0-9a-f]{32}$/);
    expect(c?.httpOnly).toBe(true);
    expect(c?.sameSite).toBe("lax");
    expect(res.headers.get("Cache-Control")).toBe("private, no-store");
    const [url, init] = f.mock.calls[0];
    expect(String(url)).toContain(TOUCHPOINT_PATH);
    expect(new Headers(init.headers).get("cookie")).toBeNull();
  });

  it("proxy：已退出（Sec-GPC）的老访客删除 yy_aid，不调用接口，响应不可缓存", async () => {
    const f = vi.fn();
    vi.stubGlobal("fetch", f);
    const res = (await proxy(
      new NextRequest(new URL("/help?utm_source=pinterest", "https://www.shop.test"), {
        headers: { "user-agent": UA, "sec-gpc": "1", cookie: `${ANON_COOKIE}=${AID}` },
      }),
    )) as NextResponse;
    expect(f).not.toHaveBeenCalled();
    expect(res.headers.get("set-cookie")).toContain(`${ANON_COOKIE}=;`);
    expect(res.headers.get("Cache-Control")).toBe("private, no-store");
  });

  it("proxy：结算页不调用触点接口", async () => {
    const f = vi.fn();
    vi.stubGlobal("fetch", f);
    const res = (await proxy(
      new NextRequest(new URL("/checkout?utm_source=pinterest", "https://www.shop.test"), { headers: { "user-agent": UA } }),
    )) as NextResponse;
    expect(res.headers.get("Content-Security-Policy")).toContain("nonce-");
    expect(f).not.toHaveBeenCalled();
    expect(res.cookies.get(ANON_COOKIE)).toBeUndefined();
  });
});
