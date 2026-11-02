import { afterEach, describe, expect, it, vi } from "vitest";
import {
  CONSENT_COOKIE,
  CONSENT_TEXT_VERSION,
  clearAnalyticsCookies,
  consentCookieString,
  decide,
  detectGpc,
  effectiveConsent,
  newVisitorId,
  parseConsent,
  pendingVisitorId,
  readBrowserConsent,
  serializeConsent,
  syncConsent,
  syncGpc,
  writeBrowserConsent,
  type ConsentState,
} from "./consent";

const base: ConsentState = { visitorId: "v-1234abcd-ef", analytics: true, advertising: false, version: CONSENT_TEXT_VERSION, decidedAt: 1_700_000_000 };

function clearCookies() {
  for (const c of document.cookie.split(";")) {
    const n = c.trim().split("=")[0];
    if (n) document.cookie = `${n}=; Path=/; Max-Age=0`;
  }
}

describe("同意 Cookie", () => {
  afterEach(() => {
    clearCookies();
    vi.unstubAllGlobals();
  });

  it("序列化与解析往返，只含访客 id、两个布尔值、版本与时间", () => {
    const raw = serializeConsent(base);
    expect(decodeURIComponent(raw)).toBe(`v=${CONSENT_TEXT_VERSION}&id=v-1234abcd-ef&a=1&d=0&t=1700000000`);
    expect(parseConsent(`other=1; ${CONSENT_COOKIE}=${raw}`)).toEqual(base);
  });

  it("不存在、版本变化、访客 id 不合法或编码损坏时视为未决定", () => {
    expect(parseConsent("")).toBeNull();
    expect(parseConsent(`${CONSENT_COOKIE}=${encodeURIComponent("v=cookie-v0&id=v-1234abcd-ef&a=1&d=1&t=1")}`)).toBeNull();
    expect(parseConsent(`${CONSENT_COOKIE}=${encodeURIComponent(`v=${CONSENT_TEXT_VERSION}&id=x@y&a=1`)}`)).toBeNull();
    expect(parseConsent(`${CONSENT_COOKIE}=%E0%A4%A`)).toBeNull();
    const noTime = parseConsent(`${CONSENT_COOKIE}=${encodeURIComponent(`v=${CONSENT_TEXT_VERSION}&id=v-1234abcd-ef`)}`);
    expect(noTime).toMatchObject({ analytics: false, advertising: false, decidedAt: 0 });
  });

  it("Cookie 属性：一方、Path=/、12 个月、SameSite=Lax，HTTPS 时 Secure", () => {
    expect(consentCookieString(base, false)).toMatch(/^yy_consent=.+; Path=\/; Max-Age=31536000; SameSite=Lax$/);
    expect(consentCookieString(base, true)).toMatch(/; Secure$/);
  });

  it("浏览器读写", () => {
    expect(readBrowserConsent()).toBeNull();
    writeBrowserConsent(base);
    expect(readBrowserConsent()).toEqual(base);
  });

  it("GPC 检测只认 true", () => {
    expect(detectGpc({ globalPrivacyControl: true })).toBe(true);
    expect(detectGpc({ globalPrivacyControl: "1" })).toBe(false);
    expect(detectGpc({})).toBe(false);
    expect(detectGpc(undefined)).toBe(false);
  });

  it("生效口径：未决定全关；GPC 时广告恒关", () => {
    expect(effectiveConsent(null, false)).toEqual({ analytics: false, advertising: false });
    expect(effectiveConsent({ ...base, advertising: true }, false)).toEqual({ analytics: true, advertising: true });
    expect(effectiveConsent({ ...base, advertising: true }, true)).toEqual({ analytics: true, advertising: false });
  });

  it("新决定沿用访客 id；GPC 下广告不能打开", () => {
    const d = decide(base, { analytics: false, advertising: true }, true, 42);
    expect(d).toEqual({ visitorId: base.visitorId, version: CONSENT_TEXT_VERSION, analytics: false, advertising: false, decidedAt: 42 });
    const fresh = decide(null, { analytics: true, advertising: true }, false, 1);
    expect(fresh.visitorId).toMatch(/^v-[A-Za-z0-9-]{8,}$/);
    expect(fresh.advertising).toBe(true);
  });

  it("访客 id 在没有 randomUUID 时也能生成", () => {
    vi.stubGlobal("crypto", {});
    expect(newVisitorId()).toMatch(/^v-[a-z0-9]+-[a-z0-9]+$/);
  });

  it("回写后端：POST /privacy/consents，失败不抛", async () => {
    const fetchMock = vi.fn(async () => new Response(JSON.stringify({ analytics: true, advertising: false, gpc: false }), { status: 200, headers: { "content-type": "application/json" } }));
    vi.stubGlobal("fetch", fetchMock);
    await syncConsent(base, "BANNER");
    const [url, init] = fetchMock.mock.calls[0] as unknown as [string, RequestInit];
    expect(url).toContain("/api/buyer/v1/privacy/consents");
    expect(JSON.parse(init.body as string)).toEqual({ visitorId: base.visitorId, analytics: true, advertising: false, textVersion: CONSENT_TEXT_VERSION, source: "BANNER" });
    vi.stubGlobal("fetch", vi.fn(async () => { throw new Error("offline"); }));
    await expect(syncConsent(base, "FORM")).resolves.toBeUndefined();
  });

  it("GPC 留证：每个会话一次，只带广告 = false；没有同意 Cookie 时生成访客 id 供随后的决定沿用", async () => {
    window.sessionStorage.clear();
    const fetchMock = vi.fn(async () => new Response("{}", { status: 200, headers: { "content-type": "application/json" } }));
    vi.stubGlobal("fetch", fetchMock);
    const vid = await syncGpc(null);
    expect(vid).toMatch(/^v-/);
    expect(pendingVisitorId()).toBe(vid);
    const body = JSON.parse((fetchMock.mock.calls[0] as unknown as [string, RequestInit])[1].body as string);
    expect(body).toEqual({ visitorId: vid, advertising: false, textVersion: CONSENT_TEXT_VERSION, source: "BANNER" });
    expect(body).not.toHaveProperty("analytics");
    expect(await syncGpc(null)).toBe(vid);
    expect(fetchMock).toHaveBeenCalledTimes(1);
    expect(decide(null, { analytics: true, advertising: true }, true, 1, pendingVisitorId()).visitorId).toBe(vid);
    // 已有同意 Cookie 且访客 id 不同：按 Cookie 的 id 再留证一次
    expect(await syncGpc(base)).toBe(base.visitorId);
    expect(fetchMock).toHaveBeenCalledTimes(2);
    vi.stubGlobal("fetch", vi.fn(async () => { throw new Error("offline"); }));
    window.sessionStorage.clear();
    await expect(syncGpc(base)).resolves.toBe(base.visitorId);
  });

  it("撤回分析时清掉 GA Cookie", () => {
    document.cookie = "_ga=GA1.1.1; Path=/";
    document.cookie = "_ga_ABC=GS1; Path=/";
    document.cookie = "keep=1; Path=/";
    clearAnalyticsCookies();
    expect(document.cookie).not.toContain("_ga");
    expect(document.cookie).toContain("keep=1");
  });
});
