import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import {
  AID_PATH,
  BROWSE_SCHEMA,
  landingType,
  resetPosthogForTest,
  sanitizeBrowse,
  sessionProps,
  setPosthogActive,
  sourceClass,
  startSession,
  trackBrowse,
} from "./posthog";

const CONFIG = { host: "http://localhost:12115", key: "phc_mock_project_key" };
const AID = "0123456789abcdef0123456789abcdef";

let aid: string | null = AID;
const fetchMock = vi.fn(async (input: RequestInfo | URL, _init?: RequestInit) => {
  const url = String(input);
  if (url === AID_PATH) return new Response(JSON.stringify({ anonId: aid }), { status: 200, headers: { "content-type": "application/json" } });
  return new Response('{"status":1}', { status: 200 });
});

type Sent = { api_key: string; batch: { event: string; distinct_id: string; timestamp: string; uuid: string; properties: Record<string, unknown> }[] };

function batches(): { url: string; init: RequestInit; body: Sent }[] {
  return fetchMock.mock.calls
    .filter(([u]) => String(u).endsWith("/batch/"))
    .map(([u, init]) => ({ url: String(u), init: init as RequestInit, body: JSON.parse(String((init as RequestInit).body)) as Sent }));
}
const events = () => batches().flatMap((b) => b.body.batch);
const flush = () => new Promise((r) => setTimeout(r, 0));

function goTo(path: string) {
  window.history.pushState({}, "", path);
}

beforeEach(() => {
  aid = AID;
  resetPosthogForTest();
  fetchMock.mockClear();
  vi.stubGlobal("fetch", fetchMock);
  window.sessionStorage.clear();
  window.localStorage.clear();
  goTo("/");
});

afterEach(() => {
  vi.unstubAllGlobals();
});

describe("属性白名单与清洗", () => {
  it("只留白名单键，值按类型清洗，像个人信息的丢弃", () => {
    const p = sanitizeBrowse("product_viewed", {
      product_id: "123456789012345678",
      category_id: "jane@example.com",
      price: "19.99",
      in_stock: true,
      fulfillment_type: "PHYSICAL",
      title: "Blue Mug",
      email: "jane@example.com",
    });
    expect(p).toEqual({ product_id: "123456789012345678", price: 19.99, in_stock: true, fulfillment_type: "physical" });
  });

  it("token 与 enum 不合法、电话形态都丢弃", () => {
    const p = sanitizeBrowse("session_started", {
      landing_type: "HOME",
      utm_source: "Pinterest",
      utm_campaign: "call 415-555-0100",
      utm_content: "has space",
      source_class: "paid",
      is_returning: "yes",
    });
    expect(p).toEqual({ landing_type: "home", utm_source: "pinterest" });
  });

  it("事件名与属性键与设计表一致", () => {
    expect(Object.keys(BROWSE_SCHEMA)).toEqual(["session_started", "product_viewed", "out_of_stock_viewed"]);
    expect(Object.keys(BROWSE_SCHEMA.session_started)).toEqual([
      "landing_type",
      "utm_source",
      "utm_medium",
      "utm_campaign",
      "utm_content",
      "source_class",
      "is_returning",
    ]);
    expect(Object.keys(BROWSE_SCHEMA.product_viewed)).toEqual(["product_id", "category_id", "price", "in_stock", "fulfillment_type"]);
    expect(Object.keys(BROWSE_SCHEMA.out_of_stock_viewed)).toEqual(["product_id"]);
  });
});

describe("来源归类与落地页类型", () => {
  it("UTM → campaign；搜索 → organic；社交 → social；外站 → referral；无或站内 → direct", () => {
    expect(sourceClass(true, "https://www.google.com/", "www.vsmall.cc")).toBe("campaign");
    expect(sourceClass(false, "https://www.google.co.uk/search", "www.vsmall.cc")).toBe("organic");
    expect(sourceClass(false, "https://duckduckgo.com/", "www.vsmall.cc")).toBe("organic");
    expect(sourceClass(false, "https://l.facebook.com/l.php", "www.vsmall.cc")).toBe("social");
    expect(sourceClass(false, "https://pin.it/abc", "www.vsmall.cc")).toBe("social");
    expect(sourceClass(false, "https://t.co/xyz", "www.vsmall.cc")).toBe("social");
    expect(sourceClass(false, "https://blog.example.com/post", "www.vsmall.cc")).toBe("referral");
    expect(sourceClass(false, "", "www.vsmall.cc")).toBe("direct");
    expect(sourceClass(false, "https://www.vsmall.cc/c/kitchen", "www.vsmall.cc")).toBe("direct");
  });

  it("落地页类型按路径", () => {
    expect(landingType("/")).toBe("home");
    expect(landingType("/p/mug-1")).toBe("product");
    expect(landingType("/c/kitchen")).toBe("category");
    expect(landingType("/search")).toBe("search");
    expect(landingType("/coupons")).toBe("campaign");
    expect(landingType("/help")).toBe("other");
  });

  it("session_started 属性取 UTM 与来源", () => {
    const p = sessionProps("https://www.vsmall.cc/p/mug-1?utm_source=pinterest&utm_medium=social&utm_campaign=bf2026", "", false);
    expect(sanitizeBrowse("session_started", p)).toEqual({
      landing_type: "product",
      utm_source: "pinterest",
      utm_medium: "social",
      utm_campaign: "bf2026",
      source_class: "campaign",
      is_returning: false,
    });
  });
});

describe("发送", () => {
  it("激活后先发 session_started 再补发排队的浏览事件，请求体与约定一致", async () => {
    trackBrowse("product_viewed", { product_id: "1001", price: 5, in_stock: true, fulfillment_type: "physical" });
    expect(batches()).toHaveLength(0);
    setPosthogActive(CONFIG, true);
    await flush();
    await flush();
    const sent = batches();
    expect(sent.map((b) => b.url)).toEqual(["http://localhost:12115/batch/", "http://localhost:12115/batch/"]);
    expect(sent[0].init.credentials).toBe("omit");
    expect(sent[0].init.keepalive).toBe(true);
    expect((sent[0].init.headers as Record<string, string>)["Content-Type"]).toBe("text/plain;charset=UTF-8");
    expect(sent[0].body.api_key).toBe("phc_mock_project_key");
    const ev = events();
    expect(ev.map((e) => e.event)).toEqual(["session_started", "product_viewed"]);
    expect(ev.every((e) => e.distinct_id === AID)).toBe(true);
    expect(ev.every((e) => /^[0-9a-f-]{36}$/.test(e.uuid))).toBe(true);
    expect(ev[1].properties).toEqual({ product_id: "1001", price: 5, in_stock: true, fulfillment_type: "physical", $lib: "vsmall-web" });
    expect(Date.parse(ev[1].timestamp)).toBeGreaterThan(Date.parse(ev[0].timestamp));
  });

  it("首个页面还没有 yy_aid 时 session_started 不算已发，换页拿到 id 后补发一次", async () => {
    aid = null;
    setPosthogActive(CONFIG, true);
    await flush();
    await flush();
    expect(events()).toHaveLength(0);
    aid = AID;
    setPosthogActive(CONFIG, true);
    await flush();
    await flush();
    setPosthogActive(CONFIG, true);
    await flush();
    await flush();
    const started = events().filter((e) => e.event === "session_started");
    expect(started).toHaveLength(1);
    expect(started[0].distinct_id).toBe(AID);
  });

  it("session_started 每个浏览器会话只发一次；第二个会话标记为老访客", async () => {
    setPosthogActive(CONFIG, true);
    expect(startSession()).toBe(false);
    await flush();
    await flush();
    expect(events().filter((e) => e.event === "session_started")).toHaveLength(1);
    expect(events()[0].properties.is_returning).toBe(false);

    window.sessionStorage.clear();
    resetPosthogForTest();
    fetchMock.mockClear();
    setPosthogActive(CONFIG, true);
    await flush();
    await flush();
    expect(events()[0].properties.is_returning).toBe(true);
  });

  it("没有匿名 id 时什么都不发", async () => {
    aid = null;
    setPosthogActive(CONFIG, true);
    trackBrowse("product_viewed", { product_id: "1001" });
    await flush();
    await flush();
    expect(batches()).toHaveLength(0);
  });

  it("未激活（未同意或未配置）时不发送，停用时丢弃排队事件", async () => {
    trackBrowse("product_viewed", { product_id: "1001" });
    setPosthogActive(CONFIG, false);
    setPosthogActive(null, true);
    await flush();
    expect(fetchMock).not.toHaveBeenCalled();
  });

  it("支付与私有令牌路由不发送也不排队", async () => {
    for (const path of ["/checkout", "/pay/abc", "/delay-response", "/pickup/abc"]) {
      goTo(path);
      setPosthogActive(CONFIG, true);
      trackBrowse("product_viewed", { product_id: "1001" });
      await flush();
    }
    goTo("/");
    setPosthogActive(CONFIG, false);
    await flush();
    expect(batches()).toHaveLength(0);
  });

  it("分析服务不可用时静默", async () => {
    fetchMock.mockImplementation(async (input: RequestInfo | URL) => {
      if (String(input) === AID_PATH) return new Response(JSON.stringify({ anonId: AID }), { status: 200 });
      throw new TypeError("network");
    });
    setPosthogActive(CONFIG, true);
    trackBrowse("out_of_stock_viewed", { product_id: "1001" });
    await flush();
    await flush();
    expect(fetchMock.mock.calls.some(([u]) => String(u).endsWith("/batch/"))).toBe(true);
  });
});
