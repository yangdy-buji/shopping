import { randomUuid, request, type BuyerComponents } from "@yuanyuan/api-client";

/**
 * 厂商中立的 Cookie 同意层（用户决定 #5；隐私与合规（美国）“前端与第三方”；买家端前端架构 §8）。
 *
 * - 分类：必要（始终开启）/ 分析 / 广告。同意前不加载任何分析或广告脚本（CIPA）。
 * - 同意状态存一方 Cookie `yy_consent`（非 HttpOnly、SameSite=Lax、HTTPS 下 Secure、12 个月），只含随机访客 id、
 *   两个布尔值、文案版本与决定时间，不含任何个人信息；随时可在页脚 “Cookie settings” 撤回。
 * - GPC（navigator.globalPrivacyControl）：视为退出出售 / 共享——广告类恒为关闭且不可打开，并显示“已识别”；
 *   分析类仍须买家主动同意（设计变更 iteration-4 #81）。
 * - 保存时尽力回写后端 consent_state（POST /privacy/consents，浏览器自动带 Sec-GPC 请求头），失败不影响本地生效。
 */
export const CONSENT_COOKIE = "yy_consent";
/** 横幅与偏好中心文案版本：改文案时递增，旧版本的决定视为未决定、重新询问。 */
export const CONSENT_TEXT_VERSION = "cookie-v1";

/**
 * 当前同意文案版本（变更 iteration-5 #531）：后台“同意层”改文案时服务端升版本，经 /site/settings 下发；与浏览器里的版本不同 = 重新询问。
 * 默认值与上线时的常量相同。
 */
let textVersion = CONSENT_TEXT_VERSION;

export function setConsentTextVersion(v: string | undefined): void {
  textVersion = v && /^[A-Za-z0-9._-]{1,32}$/.test(v) ? v : CONSENT_TEXT_VERSION;
}

export function consentTextVersion(): string {
  return textVersion;
}
const MAX_AGE_SECONDS = 365 * 24 * 60 * 60;

export interface ConsentState {
  visitorId: string;
  analytics: boolean;
  advertising: boolean;
  version: string;
  /** 决定时间（epoch 秒）。 */
  decidedAt: number;
}

export type ConsentResponse = BuyerComponents["schemas"]["ConsentResponse"];

function readCookieValue(cookieHeader: string, name: string): string | undefined {
  for (const part of cookieHeader.split(";")) {
    const [k, ...v] = part.trim().split("=");
    if (k === name) return v.join("=");
  }
  return undefined;
}

/** 解析同意 Cookie；不存在、格式不对或文案版本已变化时返回 null（视为尚未决定）。 */
export function parseConsent(cookieHeader: string): ConsentState | null {
  const raw = readCookieValue(cookieHeader, CONSENT_COOKIE);
  if (!raw) return null;
  let p: URLSearchParams;
  try {
    p = new URLSearchParams(decodeURIComponent(raw));
  } catch {
    return null;
  }
  const visitorId = p.get("id") ?? "";
  const version = p.get("v") ?? "";
  if (!/^[A-Za-z0-9-]{8,64}$/.test(visitorId) || version !== textVersion) return null;
  return {
    visitorId,
    version,
    analytics: p.get("a") === "1",
    advertising: p.get("d") === "1",
    decidedAt: Number(p.get("t") ?? "0") || 0,
  };
}

export function serializeConsent(s: ConsentState): string {
  const p = new URLSearchParams({
    v: s.version,
    id: s.visitorId,
    a: s.analytics ? "1" : "0",
    d: s.advertising ? "1" : "0",
    t: String(s.decidedAt),
  });
  return encodeURIComponent(p.toString());
}

/** document.cookie 赋值串。 */
export function consentCookieString(s: ConsentState, secure: boolean): string {
  return `${CONSENT_COOKIE}=${serializeConsent(s)}; Path=/; Max-Age=${MAX_AGE_SECONDS}; SameSite=Lax${secure ? "; Secure" : ""}`;
}

export function newVisitorId(): string {
  const uuid =
    typeof crypto !== "undefined" && typeof crypto.getRandomValues === "function"
      ? randomUuid()
      : `${Date.now().toString(36)}-${Math.random().toString(36).slice(2, 12)}`;
  return `v-${uuid}`;
}

/** 浏览器是否发出全局隐私控制信号。 */
export function detectGpc(nav: { globalPrivacyControl?: unknown } | undefined): boolean {
  return nav?.globalPrivacyControl === true;
}

/** 实际生效的同意：未决定时一律关闭；GPC 时广告恒关闭。 */
export function effectiveConsent(s: ConsentState | null, gpc: boolean): { analytics: boolean; advertising: boolean } {
  if (!s) return { analytics: false, advertising: false };
  return { analytics: s.analytics, advertising: s.advertising && !gpc };
}

/** 生成新的决定（沿用已有访客 id）。 */
export function decide(
  prev: ConsentState | null,
  choice: { analytics: boolean; advertising: boolean },
  gpc: boolean,
  nowSeconds: number,
  fallbackVisitorId?: string | null,
): ConsentState {
  return {
    visitorId: prev?.visitorId ?? fallbackVisitorId ?? newVisitorId(),
    version: textVersion,
    analytics: choice.analytics,
    advertising: choice.advertising && !gpc,
    decidedAt: nowSeconds,
  };
}

/** 读当前浏览器的同意（SSR 时为 null）。 */
export function readBrowserConsent(): ConsentState | null {
  if (typeof document === "undefined") return null;
  return parseConsent(document.cookie);
}

export function writeBrowserConsent(s: ConsentState): void {
  if (typeof document === "undefined") return;
  document.cookie = consentCookieString(s, window.location.protocol === "https:");
}

/** 回写后端留证（尽力而为）。 */
export async function syncConsent(s: ConsentState, source: "BANNER" | "FORM"): Promise<void> {
  try {
    await request<ConsentResponse>("/api/buyer/v1/privacy/consents", {
      method: "POST",
      body: {
        visitorId: s.visitorId,
        analytics: s.analytics,
        advertising: s.advertising,
        textVersion: s.version,
        source,
      },
    });
  } catch {
    // 本地 Cookie 已生效；留证失败下次保存时再写
  }
}

/** 撤回分析同意时清掉 GA 的一方 Cookie（_ga、_ga_*）。 */
export function clearAnalyticsCookies(): void {
  if (typeof document === "undefined") return;
  const host = window.location.hostname;
  const domains = ["", `; Domain=${host}`, `; Domain=.${host.split(".").slice(-2).join(".")}`];
  for (const part of document.cookie.split(";")) {
    const name = part.trim().split("=")[0];
    if (name === "_ga" || name.startsWith("_ga_") || name === "_gid") {
      for (const d of domains) document.cookie = `${name}=; Path=/; Max-Age=0${d}`;
    }
  }
}

const GPC_SYNC_KEY = "yy_gpc_synced";

/**
 * GPC 留证（设计“识别 GPC……写入用户模块的同意状态”）：检测到 GPC 时每个浏览器会话回写一次（只带广告 = false，不代替买家做分析类决定；
 * 浏览器自动带 Sec-GPC，后端记 ADVERTISING / SALE_SHARING = DENIED、来源 GPC；已登录时同时写账号）。
 * 还没有同意 Cookie 时生成访客 id 并存在 sessionStorage，买家随后保存选择时沿用同一个 id。返回使用的访客 id。
 */
export async function syncGpc(existing: ConsentState | null): Promise<string | null> {
  let store: Storage | null = null;
  try {
    store = window.sessionStorage;
  } catch {
    store = null;
  }
  const synced = store?.getItem(GPC_SYNC_KEY) ?? null;
  if (synced && (!existing || existing.visitorId === synced)) return synced;
  const visitorId = existing?.visitorId ?? synced ?? newVisitorId();
  try {
    store?.setItem(GPC_SYNC_KEY, visitorId);
  } catch {
    // ignore
  }
  try {
    await request<ConsentResponse>("/api/buyer/v1/privacy/consents", {
      method: "POST",
      body: { visitorId, advertising: false, textVersion, source: "BANNER" },
    });
  } catch {
    // 尽力而为：GPC 在本浏览器已生效（广告类恒关）
  }
  return visitorId;
}

/** 本会话 GPC 留证时生成的访客 id（尚未有同意 Cookie 时）。 */
export function pendingVisitorId(): string | null {
  try {
    return window.sessionStorage.getItem(GPC_SYNC_KEY);
  } catch {
    return null;
  }
}
