/**
 * PostHog 浏览事件（平台 SPI 计划 K2；引流页「交易漏斗分析」：前端只发浏览类事件，加购之后的关键事件由服务端发；事件字典 docs/analytics/events.md）。
 *
 * 不引 posthog-js SDK，用这个手写的轻量客户端直接 POST PostHog 的 /batch/：SDK 会写 ph_* Cookie / localStorage、启动时拉远程配置与
 * feature flags、体积大，而我们只需要三个事件（session_started、product_viewed、out_of_stock_viewed），distinct_id 用第一方匿名 id yy_aid
 * （HttpOnly，经 GET /api/buyer/v1/analytics/aid 取），与服务端事件同一个 id，登录时服务端发 $identify 关联到 u_<用户 id>。
 *
 * 规则：
 * - 第三方先同意制（用户决定 K1-1）：只在已同意分析、配置了 PostHog（开关 analytics.posthog.browser）、且不在结算 / 支付路由与私有令牌路由时发送；
 *   由 PosthogLoader 按 shouldLoadPosthog 激活。未激活时事件只在内存里排队（最多 10 条），撤回或不满足条件时丢弃。
 * - 属性白名单 + 类型清洗（token / id / number / bool / enum），字符串命中邮箱、电话形态丢弃；不带商品标题、搜索词与任何个人信息。
 * - Content-Type text/plain（简单请求，免 CORS 预检），keepalive，credentials: "omit"（不把本站 Cookie 带给第三方）；失败静默。
 */
import { isPaymentRoute, looksLikePii } from "./analytics";
import { PRIVATE_TOKEN_ROUTES } from "./routes";

export interface PosthogConfig {
  host: string;
  key: string;
}

export const BROWSE_EVENTS = ["session_started", "product_viewed", "out_of_stock_viewed"] as const;
export type BrowseEvent = (typeof BROWSE_EVENTS)[number];

type Kind = "token" | "id" | "number" | "bool" | { enum: readonly string[] };

export const LANDING_TYPES = ["home", "product", "category", "campaign", "search", "other"] as const;
export const SOURCE_CLASSES = ["organic", "social", "referral", "direct", "campaign"] as const;
export const FULFILLMENT_TYPES = ["physical", "voucher", "credential", "service_appointment"] as const;

/** 事件 → 属性键 → 类型（与引流页表格、后端 FunnelEvents 同口径）。 */
export const BROWSE_SCHEMA: Record<BrowseEvent, Record<string, Kind>> = {
  session_started: {
    landing_type: { enum: LANDING_TYPES },
    utm_source: "token",
    utm_medium: "token",
    utm_campaign: "token",
    utm_content: "token",
    source_class: { enum: SOURCE_CLASSES },
    is_returning: "bool",
  },
  product_viewed: {
    product_id: "id",
    category_id: "id",
    price: "number",
    in_stock: "bool",
    fulfillment_type: { enum: FULFILLMENT_TYPES },
  },
  out_of_stock_viewed: { product_id: "id" },
};

export type BrowseProps = Record<string, string | number | boolean | null | undefined>;
type Clean = Record<string, string | number | boolean>;

const TOKEN = /^[a-z0-9._-]{1,64}$/;
const ID = /^[0-9A-Za-z_-]{1,40}$/;

function cleanValue(kind: Kind, v: unknown): string | number | boolean | undefined {
  if (v === null || v === undefined) return undefined;
  if (kind === "number") {
    const n = typeof v === "number" ? v : typeof v === "string" && v.trim() !== "" ? Number(v) : NaN;
    return Number.isFinite(n) ? n : undefined;
  }
  if (kind === "bool") return typeof v === "boolean" ? v : undefined;
  if (typeof v !== "string" || looksLikePii(v)) return undefined;
  if (kind === "id") return ID.test(v) ? v : undefined;
  const s = v.trim().toLowerCase();
  if (kind === "token") return TOKEN.test(s) ? s : undefined;
  return kind.enum.includes(s) ? s : undefined;
}

/** 白名单过滤与类型清洗：键不在名单、值类型不符或像个人信息的一律丢弃。 */
export function sanitizeBrowse(event: BrowseEvent, props: BrowseProps): Clean {
  const schema = BROWSE_SCHEMA[event];
  const out: Clean = {};
  for (const [k, kind] of Object.entries(schema)) {
    const c = cleanValue(kind, props[k]);
    if (c !== undefined) out[k] = c;
  }
  return out;
}

const SEARCH = ["google", "bing", "yahoo", "duckduckgo", "baidu"];
const SOCIAL = [
  "facebook",
  "instagram",
  "pinterest",
  "pin.it",
  "tiktok",
  "t.co",
  "twitter",
  "x.com",
  "youtube",
  "reddit",
  "linkedin",
  "threads",
  "snapchat",
];

function hostOf(url: string | undefined | null): string | null {
  if (!url) return null;
  try {
    return new URL(url).hostname.toLowerCase().replace(/^(www|m|l|lm)\./, "");
  } catch {
    return null;
  }
}

function matchesHost(host: string, name: string): boolean {
  if (name.includes(".")) return host === name || host.endsWith("." + name);
  return host.split(".").includes(name);
}

/** 来源归类：带 UTM → campaign；搜索引擎 → organic；社交平台 → social；其他外站 → referral；无来源或站内 → direct。 */
export function sourceClass(hasUtm: boolean, referrer: string | undefined | null, siteHost: string): (typeof SOURCE_CLASSES)[number] {
  if (hasUtm) return "campaign";
  const host = hostOf(referrer);
  const site = siteHost.toLowerCase().replace(/^www\./, "");
  if (!host || host === site || host.endsWith("." + site)) return "direct";
  if (SEARCH.some((s) => matchesHost(host, s))) return "organic";
  if (SOCIAL.some((s) => matchesHost(host, s))) return "social";
  return "referral";
}

/** 落地页类型（按路径）。 */
export function landingType(path: string): (typeof LANDING_TYPES)[number] {
  if (path === "/" || path === "") return "home";
  if (path.startsWith("/p/")) return "product";
  if (path.startsWith("/c/")) return "category";
  if (path === "/search" || path.startsWith("/search/")) return "search";
  if (path.startsWith("/coupons")) return "campaign";
  return "other";
}

/** session_started 的属性（从落地地址、来源与本地标记计算）。 */
export function sessionProps(href: string, referrer: string, returning: boolean): BrowseProps {
  const u = new URL(href);
  const q = u.searchParams;
  const utm = {
    utm_source: q.get("utm_source") ?? undefined,
    utm_medium: q.get("utm_medium") ?? undefined,
    utm_campaign: q.get("utm_campaign") ?? undefined,
    utm_content: q.get("utm_content") ?? undefined,
  };
  const hasUtm = !!(utm.utm_source && utm.utm_source.trim());
  return {
    landing_type: landingType(u.pathname),
    ...utm,
    source_class: sourceClass(hasUtm, referrer, u.hostname),
    is_returning: returning,
  };
}

export function isPrivateTokenRoute(path: string): boolean {
  return PRIVATE_TOKEN_ROUTES.some((p) => path === p || path.startsWith(p + "/"));
}

// ---------------------------------------------------------------- 发送

const SESSION_KEY = "yy_ph_session";
const SEEN_KEY = "yy_ph_seen";
export const AID_PATH = "/api/buyer/v1/analytics/aid";
const MAX_PENDING = 10;

let config: PosthogConfig | null = null;
let active = false;
let anonId: Promise<string | null> | null = null;
let pending: { event: BrowseEvent; props: Clean; at: string }[] = [];
let sessionSending = false;

function uuid(): string {
  try {
    return crypto.randomUUID();
  } catch {
    return "xxxxxxxx-xxxx-4xxx-yxxx-xxxxxxxxxxxx".replace(/[xy]/g, (c) => {
      const r = (Math.random() * 16) | 0;
      return (c === "x" ? r : (r & 0x3) | 0x8).toString(16);
    });
  }
}

function fetchAnonId(): Promise<string | null> {
  if (!anonId) {
    const p: Promise<string | null> = fetch(AID_PATH, { credentials: "same-origin", cache: "no-store" })
      .then((r) => (r.ok ? r.json() : null))
      .then((b: { anonId?: unknown } | null) =>
        typeof b?.anonId === "string" && /^[A-Za-z0-9-]{16,40}$/.test(b.anonId) ? b.anonId : null,
      )
      .catch(() => null);
    anonId = p;
    // 还没有 yy_aid（首个页面的触点接口超时、Cookie 尚未下发）时不缓存空值，下次再取
    void p.then((id) => {
      if (!id && anonId === p) anonId = null;
    });
  }
  return anonId;
}

function currentPath(): string {
  return typeof window === "undefined" ? "/" : window.location.pathname;
}

function sendable(): boolean {
  const path = currentPath();
  return active && !!config && !isPaymentRoute(path) && !isPrivateTokenRoute(path);
}

/** 发送一批；拿不到匿名 id 或不可发送时返回 false（调用方可保留事件稍后再发）。 */
async function send(events: { event: BrowseEvent; props: Clean; at: string }[]): Promise<boolean> {
  const c = config;
  if (!c || events.length === 0) return false;
  const id = await fetchAnonId();
  if (!id || !sendable()) return false;
  const body = {
    api_key: c.key,
    batch: events.map((e) => ({
      event: e.event,
      distinct_id: id,
      timestamp: e.at,
      uuid: uuid(),
      properties: { ...e.props, $lib: "vsmall-web" },
    })),
  };
  try {
    await fetch(`${c.host.replace(/\/+$/, "")}/batch/`, {
      method: "POST",
      body: JSON.stringify(body),
      headers: { "Content-Type": "text/plain;charset=UTF-8" },
      keepalive: true,
      credentials: "omit",
      mode: "cors",
    });
  } catch {
    // 分析服务不可用：静默
  }
  return true;
}

/**
 * 激活或停用（PosthogLoader 按 shouldLoadPosthog 调用）。激活时先发本会话的 session_started 再补发排队事件；停用时丢弃排队事件。
 * 撤回同意后也丢弃已缓存的匿名 id（之后重新同意再取）。
 */
export function setPosthogActive(next: PosthogConfig | null, on: boolean): void {
  config = next;
  active = on && !!next;
  if (!active) {
    pending = [];
    if (!on) anonId = null;
    return;
  }
  // 先发 session_started，再补发排队事件；排队事件改用激活时刻之后的时间（详情页的 product_viewed 在加载器激活前就已排队，
  // 漏斗按时间排序，不能早于 session_started）
  startSession();
  const at = new Date(Date.now() + 1).toISOString();
  const q = pending.map((e) => ({ ...e, at }));
  pending = [];
  void send(q);
}

/** 记录一个浏览事件；未激活时排队（只排已同意的调用方传来的事件，见 TrackBrowse）。 */
export function trackBrowse(event: BrowseEvent, props: BrowseProps): void {
  if (typeof window === "undefined" || !(BROWSE_EVENTS as readonly string[]).includes(event)) return;
  const e = { event, props: sanitizeBrowse(event, props), at: new Date().toISOString() };
  if (!sendable()) {
    if (!isPaymentRoute(currentPath()) && !isPrivateTokenRoute(currentPath())) {
      pending = [...pending, e].slice(-MAX_PENDING);
    }
    return;
  }
  void send([e]);
}

/**
 * 每个浏览器会话只发一次 session_started（sessionStorage 标记）；is_returning 看 localStorage 标记。标记在真正发出后才写：
 * 还没有匿名 id（首个页面的 yy_aid 尚未下发）时本次不算，下一个页面再发（激活时会再调用）。
 */
export function startSession(): boolean {
  if (typeof window === "undefined" || !sendable() || sessionSending) return false;
  try {
    if (window.sessionStorage.getItem(SESSION_KEY)) return false;
  } catch {
    return false;
  }
  let returning = false;
  try {
    returning = window.localStorage.getItem(SEEN_KEY) === "1";
  } catch {
    // 存储被禁用：按新访客
  }
  const props = sessionProps(window.location.href, document.referrer, returning);
  sessionSending = true;
  void send([{ event: "session_started", props: sanitizeBrowse("session_started", props), at: new Date().toISOString() }])
    .then((sent) => {
      if (!sent) return;
      try {
        window.sessionStorage.setItem(SESSION_KEY, "1");
        window.localStorage.setItem(SEEN_KEY, "1");
      } catch {
        // ignore
      }
    })
    .finally(() => {
      sessionSending = false;
    });
  return true;
}

/** 测试用：重置模块状态。 */
export function resetPosthogForTest(): void {
  config = null;
  active = false;
  anonId = null;
  pending = [];
  sessionSending = false;
}
