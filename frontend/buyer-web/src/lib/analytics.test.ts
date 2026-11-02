import { afterEach, beforeEach, describe, expect, it } from "vitest";
import {
  ALLOWED_ITEM_KEYS,
  ALLOWED_PARAM_KEYS,
  ECOMMERCE_EVENTS,
  amount,
  discardQueued,
  flushQueued,
  isPaymentRoute,
  itemListParams,
  itemParams,
  looksLikePii,
  orderParams,
  refundParams,
  sanitize,
  setAnalyticsAllowed,
  track,
  type EcommerceParams,
} from "./analytics";

type W = Window & { dataLayer?: unknown[]; gtag?: (...a: unknown[]) => void };
const w = () => window as W;
const pushed = () => (w().dataLayer ?? []).filter((e) => (e as { event?: string }).event) as { event: string; ecommerce: EcommerceParams }[];

/** 断言埋点参数只含白名单键，且任何字符串值都不像个人信息。 */
function assertNoPii(p: EcommerceParams) {
  for (const k of Object.keys(p)) expect(ALLOWED_PARAM_KEYS as readonly string[]).toContain(k);
  for (const it of p.items ?? []) {
    for (const k of Object.keys(it)) expect(ALLOWED_ITEM_KEYS as readonly string[]).toContain(k);
  }
  const strings = JSON.stringify(p).match(/"[^"]*"/g) ?? [];
  for (const s of strings) expect(looksLikePii(s.slice(1, -1)), s).toBe(false);
  expect(JSON.stringify(p)).not.toMatch(/"(email|phone|name|item_name|address|first_name|last_name|street|zip|postal_code|user_id)"/i);
}

describe("埋点（GA4 推荐电商事件，无个人信息）", () => {
  beforeEach(() => {
    w().dataLayer = [];
    delete w().gtag;
    window.sessionStorage.clear();
    window.localStorage.clear();
    window.history.replaceState(null, "", "/");
    setAnalyticsAllowed(true);
  });
  afterEach(() => setAnalyticsAllowed(false));

  it("七个核心事件", () => {
    expect([...ECOMMERCE_EVENTS]).toEqual(["view_item_list", "view_item", "add_to_cart", "begin_checkout", "add_payment_info", "purchase", "refund"]);
  });

  it("白名单过滤：去掉标题、邮箱、电话、地址等键与疑似个人信息的值", () => {
    const p = sanitize({
      currency: "USD",
      value: 12.5,
      email: "a@b.example",
      transaction_id: "jane@example.com",
      item_list_name: "(415) 555-0101",
      items: [{ item_id: "1001", item_name: "Kettle", price: 10, quantity: 2, address: "1 Main St", item_category: "Kitchen" }, { item_name: "no id" }],
      shipping_address: "x",
    });
    expect(p).toEqual({ currency: "USD", value: 12.5, items: [{ item_id: "1001", price: 10, quantity: 2, item_category: "Kitchen" }] });
    assertNoPii(p);
    expect(sanitize({ value: Number.NaN, currency: "", items: "x" })).toEqual({});
  });

  it("雪花 id 与金额不会被电话规则误伤", () => {
    expect(looksLikePii("1937465012345678901")).toBe(false);
    expect(looksLikePii("PR-1937465012345678901")).toBe(false);
    expect(looksLikePii("415-555-0101")).toBe(true);
    expect(looksLikePii("+1 415 555 0101")).toBe(true);
    expect(looksLikePii("someone@example.com")).toBe(true);
    expect(amount("12.30")).toBe(12.3);
    expect(amount("")).toBeUndefined();
    expect(amount(undefined)).toBeUndefined();
    expect(amount("abc")).toBeUndefined();
  });

  it("各事件构造器只产出 id、金额、数量、类目", () => {
    const list = itemListParams("category_9", "Kitchen", [{ lowestOfferId: "501", minPrice: { amount: "19.99", currency: "USD" } }, { lowestOfferId: undefined }], "Kitchen");
    expect(list.items).toEqual([{ item_id: "501", price: 19.99, index: 0, item_category: "Kitchen", item_list_id: "category_9" }]);
    expect(itemListParams("search_results", "Search results", []).currency).toBe("USD");
    const item = itemParams("501", { amount: "19.99", currency: "USD" }, 2);
    expect(item).toEqual({ currency: "USD", value: 39.98, items: [{ item_id: "501", price: 19.99, quantity: 2 }] });
    expect(itemParams("501", undefined).value).toBeUndefined();
    const order = orderParams({
      orderNo: "S100",
      price: { payAmount: { amount: "45.10", currency: "USD" } },
      lines: [{ offerId: "501", unitPrice: { amount: "19.99" }, quantity: "2" }, { offerId: undefined }],
    });
    expect(order).toEqual({ transaction_id: "S100", currency: "USD", value: 45.1, items: [{ item_id: "501", price: 19.99, quantity: 2 }] });
    expect(orderParams({}).currency).toBe("USD");
    const refund = refundParams({ summary: { orderNo: "S100", refundTotal: { amount: "19.99", currency: "USD" } }, items: [{ offerId: "501", quantity: "1" }] });
    expect(refund).toEqual({ transaction_id: "S100", currency: "USD", value: 19.99, items: [{ item_id: "501", quantity: 1 }] });
    expect(refundParams({}).items).toEqual([]);
    for (const p of [list, item, order, refund]) assertNoPii(sanitize(p as Record<string, unknown>));
  });

  it("未同意分析时什么都不记录", () => {
    setAnalyticsAllowed(false);
    track("view_item", itemParams("501", { amount: "1.00" }));
    expect(pushed()).toEqual([]);
    expect(flushQueued()).toBe(0);
  });

  it("同意后写入 dataLayer（先清空 ecommerce），并调用已加载的 gtag", () => {
    const calls: unknown[][] = [];
    w().gtag = (...a: unknown[]) => calls.push(a);
    track("add_to_cart", { ...itemParams("501", { amount: "5.00", currency: "USD" }), email: "x@y.z" } as EcommerceParams);
    expect(w().dataLayer![0]).toEqual({ ecommerce: null });
    expect(pushed()[0].event).toBe("add_to_cart");
    assertNoPii(pushed()[0].ecommerce);
    expect(calls[0][0]).toBe("event");
    expect(calls[0][1]).toBe("add_to_cart");
  });

  it("支付路由上入队，离开后补发；purchase 按子单号、refund 按售后单号去重", () => {
    expect(isPaymentRoute("/checkout")).toBe(true);
    expect(isPaymentRoute("/checkout/result")).toBe(true);
    expect(isPaymentRoute("/pay")).toBe(true);
    expect(isPaymentRoute("/payments")).toBe(false);
    expect(isPaymentRoute("/cart")).toBe(false);

    window.history.replaceState(null, "", "/checkout/result");
    track("add_payment_info", { currency: "USD", value: 10, payment_type: "CARD" });
    track("purchase", { transaction_id: "S1", value: 10, currency: "USD" });
    expect(pushed()).toEqual([]);

    window.history.replaceState(null, "", "/orders/S1");
    expect(flushQueued()).toBe(2);
    expect(pushed().map((e) => e.event)).toEqual(["add_payment_info", "purchase"]);
    // 再次进入结果页不会重复记 purchase
    track("purchase", { transaction_id: "S1", value: 10, currency: "USD" }, { path: "/orders/S1" });
    expect(pushed().filter((e) => e.event === "purchase")).toHaveLength(1);
    // 同一子单两次售后各记一次 refund
    track("refund", { transaction_id: "S1", value: 3 }, { dedupeId: "AS1" });
    track("refund", { transaction_id: "S1", value: 3 }, { dedupeId: "AS1" });
    track("refund", { transaction_id: "S1", value: 4 }, { dedupeId: "AS2" });
    expect(pushed().filter((e) => e.event === "refund")).toHaveLength(2);
  });

  it("撤回同意时丢弃队列；页面加载时的未就绪状态不清队列", () => {
    track("begin_checkout", { value: 1 }, { path: "/checkout" });
    setAnalyticsAllowed(false);
    setAnalyticsAllowed(true);
    expect(flushQueued()).toBe(1);
    track("begin_checkout", { value: 1 }, { path: "/checkout" });
    discardQueued();
    expect(flushQueued()).toBe(0);
  });

  it("存储不可用时不抛错", () => {
    const orig = Object.getOwnPropertyDescriptor(window, "sessionStorage")!;
    Object.defineProperty(window, "sessionStorage", { configurable: true, get: () => { throw new Error("blocked"); } });
    try {
      expect(() => track("begin_checkout", { value: 1 }, { path: "/checkout" })).not.toThrow();
      expect(flushQueued()).toBe(0);
    } finally {
      Object.defineProperty(window, "sessionStorage", orig);
    }
  });
});
