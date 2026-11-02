/**
 * GA4 推荐电商事件的 dataLayer（用户决定 #5；买家端前端架构 §8；事件字典 docs/analytics/events.md）。
 *
 * 规则：
 * - 只在“已同意分析”时记录；未同意时什么都不做（不入队、不写 dataLayer）。
 * - 参数白名单：只用 id、金额、数量、类目（item_id、price、quantity、item_category、index、item_list_id / item_list_name、
 *   currency、value、transaction_id、payment_type）。不带商品标题与任何个人信息；字符串值命中邮箱 / 电话形态时丢弃（兜底）。
 * - 结算与支付路由（/checkout、/pay）不加载任何分析脚本（PCI DSS 4.0.1 SAQ A）：在这些页面产生的事件先存 sessionStorage，
 *   离开支付路由、分析脚本加载后再补发（设计变更 iteration-4 #82）。
 * - purchase / refund 按 transaction_id（子单号）去重，同一浏览器只发一次。
 */
import { PAYMENT_ROUTES } from "./routes";

export const ECOMMERCE_EVENTS = [
  "view_item_list",
  "view_item",
  "add_to_cart",
  "begin_checkout",
  "add_payment_info",
  "purchase",
  "refund",
] as const;
export type EcommerceEvent = (typeof ECOMMERCE_EVENTS)[number];

export interface AnalyticsItem {
  item_id: string;
  price?: number;
  quantity?: number;
  item_category?: string;
  index?: number;
  item_list_id?: string;
}

export interface EcommerceParams {
  currency?: string;
  value?: number;
  transaction_id?: string;
  item_list_id?: string;
  item_list_name?: string;
  payment_type?: string;
  items?: AnalyticsItem[];
}

export const ALLOWED_PARAM_KEYS = [
  "currency",
  "value",
  "transaction_id",
  "item_list_id",
  "item_list_name",
  "payment_type",
  "items",
] as const;
export const ALLOWED_ITEM_KEYS = ["item_id", "price", "quantity", "item_category", "index", "item_list_id"] as const;

const EMAIL = /[^\s@]+@[^\s@]+\.[^\s@]+/;
const PHONE = /(\+?1[\s.-]?)?\(?\d{3}\)?[\s.-]?\d{3}[\s.-]?\d{4}/;

/** 看起来像个人信息（邮箱、美国电话）的字符串。id 是纯数字时长度通常 ≥ 15，不会被电话规则误伤（规则要求分隔形态或 10–11 位）。 */
export function looksLikePii(v: string): boolean {
  if (EMAIL.test(v)) return true;
  const digits = v.replace(/\D/g, "");
  return PHONE.test(v) && (digits.length === 10 || digits.length === 11);
}

function cleanScalar(v: unknown): string | number | undefined {
  if (typeof v === "number") return Number.isFinite(v) ? v : undefined;
  if (typeof v === "string") return v === "" || looksLikePii(v) ? undefined : v.slice(0, 100);
  return undefined;
}

/** 白名单过滤：去掉不在名单内的键与疑似个人信息的值。 */
export function sanitize(params: Record<string, unknown>): EcommerceParams {
  const out: Record<string, unknown> = {};
  for (const k of ALLOWED_PARAM_KEYS) {
    const v = params[k];
    if (k === "items") {
      if (Array.isArray(v)) {
        out.items = v
          .map((it) => {
            const item: Record<string, unknown> = {};
            for (const ik of ALLOWED_ITEM_KEYS) {
              const c = cleanScalar((it as Record<string, unknown>)?.[ik]);
              if (c !== undefined) item[ik] = c;
            }
            return item;
          })
          .filter((it) => typeof it.item_id === "string");
      }
      continue;
    }
    const c = cleanScalar(v);
    if (c !== undefined) out[k] = c;
  }
  return out as EcommerceParams;
}

/** 金额字符串 → GA4 要求的数值（仅用于统计上报，不参与任何金额计算）。 */
export function amount(v: string | undefined | null): number | undefined {
  if (v == null || v === "") return undefined;
  const n = Number(v);
  return Number.isFinite(n) ? n : undefined;
}

export function isPaymentRoute(path: string): boolean {
  return PAYMENT_ROUTES.some((p) => path === p || path.startsWith(p + "/"));
}

type DataLayerWindow = Window & {
  dataLayer?: unknown[];
  gtag?: (...args: unknown[]) => void;
};

const QUEUE_KEY = "yy_ga_queue";
const SENT_KEY = "yy_ga_sent";

interface Pending {
  event: EcommerceEvent;
  params: EcommerceParams;
  key: string | null;
}

function storage(kind: "session" | "local"): Storage | null {
  try {
    return kind === "session" ? window.sessionStorage : window.localStorage;
  } catch {
    return null;
  }
}

function readJson<T>(s: Storage | null, key: string, fallback: T): T {
  try {
    const v = s?.getItem(key);
    return v ? (JSON.parse(v) as T) : fallback;
  } catch {
    return fallback;
  }
}

function writeJson(s: Storage | null, key: string, v: unknown) {
  try {
    s?.setItem(key, JSON.stringify(v));
  } catch {
    // 隐私模式或存储被禁用：放弃
  }
}

/** 当前是否已同意分析：由同意层在挂载与变化时设置（模块级状态，避免事件埋点依赖 React 上下文）。 */
let analyticsAllowed = false;
export function setAnalyticsAllowed(v: boolean) {
  analyticsAllowed = v;
}

/** 买家撤回分析同意时丢弃尚未补发的事件（页面加载时同意层尚未就绪不算撤回，不能清队列）。 */
export function discardQueued() {
  try {
    window.sessionStorage.removeItem(QUEUE_KEY);
  } catch {
    // ignore
  }
}

/** purchase 默认按 transaction_id 去重；refund 一个子单可能有多次售后，调用方传售后单号。 */
function dedupeKey(event: EcommerceEvent, params: EcommerceParams, dedupeId?: string): string | null {
  if (dedupeId) return `${event}:${dedupeId}`;
  return (event === "purchase" || event === "refund") && params.transaction_id
    ? `${event}:${params.transaction_id}`
    : null;
}

function emit(w: DataLayerWindow, event: EcommerceEvent, params: EcommerceParams, key: string | null) {
  const local = storage("local");
  if (key) {
    const sent = readJson<string[]>(local, SENT_KEY, []);
    if (sent.includes(key)) return;
    writeJson(local, SENT_KEY, [...sent, key].slice(-50));
  }
  w.dataLayer = w.dataLayer ?? [];
  w.dataLayer.push({ ecommerce: null });
  w.dataLayer.push({ event, ecommerce: params });
  w.gtag?.("event", event, params);
}

/** 记录一个电商事件。未同意分析时直接丢弃；在支付路由上先入队。 */
export function track(event: EcommerceEvent, raw: EcommerceParams, opts: { path?: string; dedupeId?: string } = {}): void {
  if (typeof window === "undefined" || !analyticsAllowed) return;
  const params = sanitize(raw as Record<string, unknown>);
  const key = dedupeKey(event, params, opts.dedupeId);
  const w = window as DataLayerWindow;
  if (isPaymentRoute(opts.path ?? w.location.pathname)) {
    const s = storage("session");
    const q = readJson<Pending[]>(s, QUEUE_KEY, []);
    writeJson(s, QUEUE_KEY, [...q, { event, params, key }].slice(-20));
    return;
  }
  emit(w, event, params, key);
}

/** 补发支付路由上入队的事件（分析脚本在非支付页加载后调用）。 */
export function flushQueued(): number {
  if (typeof window === "undefined" || !analyticsAllowed) return 0;
  const s = storage("session");
  const q = readJson<Pending[]>(s, QUEUE_KEY, []);
  try {
    s?.removeItem(QUEUE_KEY);
  } catch {
    // ignore
  }
  for (const p of q) {
    if ((ECOMMERCE_EVENTS as readonly string[]).includes(p.event)) {
      emit(window as DataLayerWindow, p.event, sanitize(p.params as Record<string, unknown>), p.key ?? null);
    }
  }
  return q.length;
}

/** 商品卡片列表 → view_item_list 参数。 */
export function itemListParams(
  listId: string,
  listName: string,
  cards: { lowestOfferId?: string; minPrice?: { amount?: string; currency?: string } | null }[],
  category?: string,
): EcommerceParams {
  const items = cards
    .filter((c) => c.lowestOfferId)
    .map((c, i) => ({
      item_id: c.lowestOfferId!,
      price: amount(c.minPrice?.amount),
      index: i,
      item_category: category,
      item_list_id: listId,
    }));
  return {
    item_list_id: listId,
    item_list_name: listName,
    currency: cards.find((c) => c.minPrice?.currency)?.minPrice?.currency ?? "USD",
    items,
  };
}

/** 单个商品（详情、加购）。 */
export function itemParams(offerId: string, price: { amount?: string; currency?: string } | undefined, quantity = 1): EcommerceParams {
  const p = amount(price?.amount);
  return {
    currency: price?.currency ?? "USD",
    value: p === undefined ? undefined : Math.round(p * quantity * 100) / 100,
    items: [{ item_id: offerId, price: p, quantity }],
  };
}

/** 订单（子单）→ purchase / refund 参数：transaction_id 为子单号。 */
export function orderParams(order: {
  orderNo?: string;
  price?: { payAmount?: { amount?: string; currency?: string }; tax?: { amount?: string }; freight?: { amount?: string } };
  lines?: { offerId?: string; unitPrice?: { amount?: string }; quantity?: string }[];
}): EcommerceParams {
  return {
    transaction_id: order.orderNo,
    currency: order.price?.payAmount?.currency ?? "USD",
    value: amount(order.price?.payAmount?.amount),
    items: (order.lines ?? [])
      .filter((l) => l.offerId)
      .map((l) => ({ item_id: l.offerId!, price: amount(l.unitPrice?.amount), quantity: amount(l.quantity) })),
  };
}

/** 售后退款 → refund 参数：transaction_id 为子单号（与 purchase 一致），金额为本次退款合计。 */
export function refundParams(d: {
  summary?: { orderNo?: string; refundTotal?: { amount?: string; currency?: string } };
  items?: { offerId?: string; quantity?: string }[];
}): EcommerceParams {
  return {
    transaction_id: d.summary?.orderNo,
    currency: d.summary?.refundTotal?.currency ?? "USD",
    value: amount(d.summary?.refundTotal?.amount),
    items: (d.items ?? []).filter((i) => i.offerId).map((i) => ({ item_id: i.offerId!, quantity: amount(i.quantity) })),
  };
}
