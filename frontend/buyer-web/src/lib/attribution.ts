import { CONSENT_COOKIE } from "@/lib/consent";
import { PAYMENT_ROUTES } from "@/lib/routes";

/**
 * 来源归因的落地触点（引流页「来源归因」3；平台 SPI 计划 K1）。由 proxy（Next 服务端入口）在页面请求上调用：
 *
 * - 第一方 Cookie `yy_aid`：随机匿名访客 id（HttpOnly、SameSite=Lax、30 天），只用于来源归因，不含个人信息；下单时后端读它随订单保存。
 *   只在后端回答 `tracking = true`（功能开关打开且访客未退出）时下发，开关关闭的环境不会出现这个 Cookie。
 * - 触发：新访客（还没有 yy_aid）、URL 带 UTM、来自外站的 referrer。站内跳转、客户端导航与预取（RSC）、HEAD、机器人、API、
 *   结算与支付路由（PAYMENT_ROUTES，PCI 收银页不做任何追踪）不调用。
 * - 退出制：同意 Cookie 里分析为拒绝（不论文案版本）或请求带 `Sec-GPC: 1` 时不调用，并删除已有的 yy_aid；后端还会按同意记录再判一次。
 * - 服务端到服务端调用 `POST /api/buyer/v1/analytics/touchpoints`，超时 300 毫秒，失败或超时页面照常渲染。只转发 UTM 与来源主机，不转发完整地址。
 */
export const ANON_COOKIE = "yy_aid";
export const ANON_MAX_AGE_SECONDS = 30 * 24 * 60 * 60;
export const TOUCHPOINT_PATH = "/api/buyer/v1/analytics/touchpoints";
export const TOUCHPOINT_TIMEOUT_MS = 300;

const ANON_ID = /^[A-Za-z0-9-]{16,40}$/;
const BOT_UA = /bot|crawl|spider|slurp|preview|facebookexternalhit|headless|lighthouse|curl\/|wget\/|python-|go-http-client/i;
const UTM_KEYS = ["utm_source", "utm_medium", "utm_campaign", "utm_content", "utm_id"] as const;

export type LandingType = "HOME" | "PRODUCT" | "CATEGORY" | "CAMPAIGN" | "OTHER";

export interface TouchpointPayload {
  anonId: string;
  utmSource?: string;
  utmMedium?: string;
  utmCampaign?: string;
  utmContent?: string;
  utmId?: string;
  referrerHost?: string;
  landingType: LandingType;
  occurredAt: string;
}

export interface TouchpointResult {
  tracking: boolean;
  recorded: boolean;
}

export function validAnonId(v: string | undefined | null): v is string {
  return !!v && ANON_ID.test(v);
}

/** 24 位字母数字随机串（不含 _，与用户模块同意记录的访客 id 格式 [A-Za-z0-9-]{8,64} 兼容）。 */
export function newAnonId(): string {
  const alphabet = "0123456789ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz";
  const bytes = new Uint8Array(24);
  crypto.getRandomValues(bytes);
  let out = "";
  // 248 = 62 × 4：丢弃 ≥ 248 的字节避免取模偏差，不够再取
  while (out.length < 24) {
    for (const b of bytes) {
      if (b < 248 && out.length < 24) out += alphabet[b % 62];
    }
    crypto.getRandomValues(bytes);
  }
  return out;
}

function startsWithAny(path: string, prefixes: string[]) {
  return prefixes.some((p) => path === p || path.startsWith(p + "/"));
}

export function landingType(path: string): LandingType {
  if (path === "/" || path === "") return "HOME";
  if (path.startsWith("/p/")) return "PRODUCT";
  if (path.startsWith("/c/")) return "CATEGORY";
  if (path.startsWith("/promotions") || path.startsWith("/campaigns") || path.startsWith("/coupons")) return "CAMPAIGN";
  return "OTHER";
}

/** 是否是可以采集触点的页面请求（文档请求、GET、非 API / 结算 / 支付、非预取、非机器人）。 */
export function isTrackablePageRequest(method: string, path: string, headers: Headers): boolean {
  if (method !== "GET") return false;
  if (path.startsWith("/api/") || path.startsWith("/_next/")) return false;
  if (startsWithAny(path, PAYMENT_ROUTES)) return false;
  // 客户端导航与预取（App Router 的 RSC 请求）是站内跳转，不是落地
  if (headers.get("rsc") || headers.get("next-router-prefetch") || headers.get("purpose") === "prefetch") return false;
  if (headers.get("sec-purpose")?.includes("prefetch")) return false;
  const ua = headers.get("user-agent") ?? "";
  return ua !== "" && !BOT_UA.test(ua);
}

/** 访客已退出：同意 Cookie 里分析为拒绝（不看文案版本，旧版本的拒绝同样有效），或带 GPC。 */
export function optedOut(cookieHeader: string, headers: Headers): boolean {
  if (headers.get("sec-gpc")?.trim() === "1") return true;
  for (const part of cookieHeader.split(";")) {
    const [k, ...v] = part.trim().split("=");
    if (k !== CONSENT_COOKIE) continue;
    try {
      return new URLSearchParams(decodeURIComponent(v.join("="))).get("a") === "0";
    } catch {
      return false;
    }
  }
  return false;
}

/** referrer 的主机名（只取主机）；无效为 undefined。 */
export function referrerHost(referer: string | null): string | undefined {
  if (!referer) return undefined;
  try {
    const u = new URL(referer);
    return u.protocol === "http:" || u.protocol === "https:" ? u.hostname.toLowerCase() : undefined;
  } catch {
    return undefined;
  }
}

/**
 * 组装触点；没有理由调用时返回 null。理由：新访客、带 UTM、外站 referrer（ownHost 为本次请求的主机；子域名也算站内，最终以后端判定为准）。
 */
export function touchpointPayload(
  url: URL,
  referer: string | null,
  anonId: string,
  isNewVisitor: boolean,
  now: Date = new Date(),
): TouchpointPayload | null {
  const q = url.searchParams;
  const utm = Object.fromEntries(UTM_KEYS.map((k) => [k, q.get(k)?.slice(0, 128) || undefined])) as Record<
    (typeof UTM_KEYS)[number],
    string | undefined
  >;
  const host = referrerHost(referer);
  const own = url.hostname.toLowerCase();
  const external = !!host && host !== own && !host.endsWith("." + own) && !own.endsWith("." + host);
  if (!isNewVisitor && !utm.utm_source && !external) return null;
  return {
    anonId,
    utmSource: utm.utm_source,
    utmMedium: utm.utm_medium,
    utmCampaign: utm.utm_campaign,
    utmContent: utm.utm_content,
    utmId: utm.utm_id,
    referrerHost: external ? host : undefined,
    landingType: landingType(url.pathname),
    occurredAt: now.toISOString(),
  };
}

/** 调用后端触点接口；失败、超时、非 2xx 一律返回 null，不抛异常。 */
export async function sendTouchpoint(
  payload: TouchpointPayload,
  gpc: boolean,
  options: { baseUrl?: string; timeoutMs?: number; fetchImpl?: typeof fetch } = {},
): Promise<TouchpointResult | null> {
  const baseUrl = options.baseUrl ?? process.env.API_INTERNAL_URL ?? "http://localhost:8080";
  const fetchImpl = options.fetchImpl ?? fetch;
  const controller = new AbortController();
  const timer = setTimeout(() => controller.abort(), options.timeoutMs ?? TOUCHPOINT_TIMEOUT_MS);
  try {
    const headers: Record<string, string> = { "Content-Type": "application/json" };
    if (gpc) headers["Sec-GPC"] = "1";
    const res = await fetchImpl(baseUrl + TOUCHPOINT_PATH, {
      method: "POST",
      headers,
      body: JSON.stringify(payload),
      signal: controller.signal,
      cache: "no-store",
    });
    if (!res.ok) return null;
    const body = (await res.json()) as Partial<TouchpointResult>;
    return { tracking: body.tracking === true, recorded: body.recorded === true };
  } catch {
    return null;
  } finally {
    clearTimeout(timer);
  }
}

/** proxy 对 yy_aid 的处理结果：set = 下发（新访客且后端允许追踪）；clear = 删除（已退出）；none = 不动。 */
export type AnonCookieAction = { type: "set"; anonId: string } | { type: "clear" } | { type: "none" };

/**
 * proxy 入口：判定是否调用、调用后端，返回对 yy_aid 的处理。任何异常都吞掉（页面照常渲染）。
 */
export async function trackLanding(
  request: { method: string; url: string; headers: Headers; cookie: (name: string) => string | undefined },
  send: typeof sendTouchpoint = sendTouchpoint,
): Promise<AnonCookieAction> {
  try {
    const url = new URL(request.url);
    if (!isTrackablePageRequest(request.method, url.pathname, request.headers)) return { type: "none" };
    const existing = request.cookie(ANON_COOKIE);
    if (optedOut(request.headers.get("cookie") ?? "", request.headers)) {
      return existing ? { type: "clear" } : { type: "none" };
    }
    const isNew = !validAnonId(existing);
    const anonId = isNew ? newAnonId() : existing;
    const payload = touchpointPayload(url, request.headers.get("referer"), anonId, isNew);
    if (!payload) return { type: "none" };
    const result = await send(payload, false);
    if (!result) return { type: "none" };
    if (!result.tracking) return existing ? { type: "clear" } : { type: "none" };
    return isNew ? { type: "set", anonId } : { type: "none" };
  } catch {
    return { type: "none" };
  }
}
