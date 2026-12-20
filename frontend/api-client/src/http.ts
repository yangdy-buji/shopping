import { ApiError, invalidBodyError, networkError, toApiError } from "./errors";
import { randomUuid } from "./uuid";

/**
 * 统一 fetch 封装（两个前端共用）：
 * - 同域调用，浏览器自动携带 HttpOnly 会话 Cookie（credentials: "include"）
 * - 非 GET 请求带 X-XSRF-TOKEN（取自可读 Cookie XSRF-TOKEN；API 与鉴权规范 §7）
 * - 有副作用的 POST 可带 Idempotency-Key（§5）
 * - 失败统一抛 ApiError（code、message、traceId）；429 另带 retryAfterSeconds（Retry-After 头），不自动重试
 * - 浏览器里默认 30 秒超时（含读响应体，可经 timeoutMs 调整或关闭）；超时与断网一样抛 COMMON_NETWORK。成功响应体不是合法 JSON 时抛 COMMON_INTERNAL，不抛 SyntaxError
 * - 带 Accept-Language：调用方没给时取页面语言 <html lang>（买家端按 Cookie / 浏览器语言协商出的界面语言，管理后台为 zh-CN），
 *   后端按它选错误文案的语言（common I18nConfiguration，i18n-plan §4.1），两端同一语言
 */
export interface RequestOptions extends Omit<RequestInit, "body"> {
  body?: unknown;
  idempotencyKey?: string;
  /** 服务端渲染时传入后端内网地址；浏览器中留空走同域。 */
  baseUrl?: string;
  /**
   * 请求超时毫秒数（含读响应体）；传 0 或 null 关闭（长连接类调用）。与调用方的 signal 同时生效。
   * 缺省：浏览器里 DEFAULT_TIMEOUT_MS；服务端渲染（没有 document）不加——带 signal 的 fetch 会退出 React 的同请求去重，
   * 服务端要超时由调用方显式传。
   */
  timeoutMs?: number | null;
}

/** 浏览器里的默认请求超时。 */
export const DEFAULT_TIMEOUT_MS = 30_000;

/**
 * 合并调用方的 signal 与超时：返回传给 fetch 的 signal 和收尾函数（请求结束后调用，清掉回退路径的定时器与监听）。
 * 优先用 AbortSignal.timeout + AbortSignal.any；旧浏览器（Safari 17.4 之前没有 AbortSignal.any）回退到 AbortController + setTimeout。
 */
function withTimeout(signal: AbortSignal | null | undefined, timeoutMs: number | null | undefined) {
  const ms = timeoutMs === undefined ? (typeof document === "undefined" ? 0 : DEFAULT_TIMEOUT_MS) : timeoutMs;
  const noop = () => undefined;
  if (!ms || ms <= 0) return { signal: signal ?? undefined, done: noop };
  if (typeof AbortSignal.timeout === "function" && (!signal || typeof AbortSignal.any === "function")) {
    const timeout = AbortSignal.timeout(ms);
    return { signal: signal ? AbortSignal.any([signal, timeout]) : timeout, done: noop };
  }
  const controller = new AbortController();
  const abort = () => controller.abort();
  const timer = setTimeout(abort, ms);
  if (signal?.aborted) abort();
  else signal?.addEventListener("abort", abort, { once: true });
  return {
    signal: controller.signal,
    done: () => {
      clearTimeout(timer);
      signal?.removeEventListener("abort", abort);
    },
  };
}

const SAFE_METHODS = new Set(["GET", "HEAD", "OPTIONS"]);

export function readCookie(name: string, cookie = typeof document === "undefined" ? "" : document.cookie) {
  const match = cookie.split("; ").find((c) => c.startsWith(name + "="));
  return match ? decodeURIComponent(match.slice(name.length + 1)) : undefined;
}

/** 页面语言（<html lang>）；服务端渲染时没有 document，由调用方显式传 Accept-Language。 */
export function pageLanguage(): string | undefined {
  return typeof document === "undefined" ? undefined : document.documentElement?.lang || undefined;
}

/**
 * 员工登录方式（GET /api/admin/v1/auth/config 的 mode；变更 5-#785）。PASSPORT 时管理后台接口 401 直接跳 Passport 登录，
 * LOCAL 时 401 照旧交给调用方（管理后台跳 /login）。管理后台拿到登录方式后调 setStaffAuthMode；缺省 LOCAL。
 */
export type StaffAuthMode = "LOCAL" | "PASSPORT";

let staffAuthMode: StaffAuthMode = "LOCAL";
/** 本页已发起跳转：同时返回的多个 401 只跳一次。 */
let redirecting = false;

/** 设置员工登录方式（未知值按 LOCAL）。同时清除本页的“已发起跳转”标记。 */
export function setStaffAuthMode(mode: string | undefined | null): void {
  staffAuthMode = mode === "PASSPORT" ? "PASSPORT" : "LOCAL";
  redirecting = false;
}

export function currentStaffAuthMode(): StaffAuthMode {
  return staffAuthMode;
}

export const PASSPORT_START_PATH = "/api/admin/v1/auth/passport/start";

/** Passport 登录入口；returnTo 为登录后回到的站内路径（含查询串）。 */
export function passportStartUrl(returnTo: string): string {
  return `${PASSPORT_START_PATH}?return=${encodeURIComponent(returnTo)}`;
}

/** 整页跳转（单独成对象，测试里可替换）。 */
export const browserNavigation = {
  assign(url: string): void {
    globalThis.location.assign(url);
  },
};

const REDIRECT_GUARD_KEY = "admin.passportRedirectAt";
const REDIRECT_GUARD_MS = 10_000;

/**
 * 现在会不会跳 Passport 登录（只读，不跳转；与 redirectToPassportSignIn 的判断一致，供页面决定显示加载中还是去 /login）。
 * 不跳的情况：在登录页（回调失败落在 /login?error=）；刚跳过一次（10 秒内，跨页面重新加载记在 sessionStorage）——Passport 登录
 * 回来会话仍无效时（如 Cookie 被拦）不会来回循环。本页已发起跳转时为 true。
 */
export function canRedirectToPassportSignIn(): boolean {
  if (redirecting) return true;
  const loc = globalThis.location;
  if (!loc || loc.pathname === "/login") return false;
  try {
    const last = Number(globalThis.sessionStorage?.getItem(REDIRECT_GUARD_KEY));
    const elapsed = Date.now() - last;
    if (last && elapsed >= 0 && elapsed < REDIRECT_GUARD_MS) return false;
  } catch {
    // 存储不可用（隐私模式等）：不做跨页防循环
  }
  return true;
}

/** 跳 Passport 登录，登录后回到 returnTo（缺省为当前路径 + 查询串）；返回是否已跳转（或本页已在跳转）。 */
export function redirectToPassportSignIn(returnTo?: string): boolean {
  if (redirecting) return true;
  if (!canRedirectToPassportSignIn()) return false;
  try {
    globalThis.sessionStorage?.setItem(REDIRECT_GUARD_KEY, String(Date.now()));
  } catch {
    // 同上
  }
  redirecting = true;
  const loc = globalThis.location;
  browserNavigation.assign(passportStartUrl(returnTo ?? loc.pathname + loc.search));
  return true;
}

/** 管理后台业务接口的 401（登录相关接口除外：/auth/config、应急登录失败等）。 */
function isStaffSessionExpiry(path: string, status: number): boolean {
  return status === 401 && path.startsWith("/api/admin/") && !path.startsWith("/api/admin/v1/auth/");
}

export function newIdempotencyKey(): string {
  return randomUuid();
}

export async function request<T>(path: string, options: RequestOptions = {}): Promise<T> {
  const unsafe = !SAFE_METHODS.has((options.method ?? "GET").toUpperCase());
  const hadToken = readCookie("XSRF-TOKEN") !== undefined;
  try {
    return await send<T>(path, options);
  } catch (e) {
    // 首个写请求时还没有 XSRF Cookie：后端拒绝的同时下发了 Cookie，重试一次即可
    if (unsafe && !hadToken && e instanceof ApiError && e.status === 403 && readCookie("XSRF-TOKEN") !== undefined) {
      return send<T>(path, options);
    }
    throw e;
  }
}

async function send<T>(path: string, options: RequestOptions): Promise<T> {
  const { body, idempotencyKey, baseUrl = "", headers, method = "GET", signal, timeoutMs, ...rest } = options;
  const h = new Headers(headers);
  h.set("Accept", "application/json");
  if (!h.has("Accept-Language")) {
    const lang = pageLanguage();
    if (lang) h.set("Accept-Language", lang);
  }
  if (body !== undefined) h.set("Content-Type", "application/json");
  if (!SAFE_METHODS.has(method.toUpperCase())) {
    const xsrf = readCookie("XSRF-TOKEN");
    if (xsrf) h.set("X-XSRF-TOKEN", xsrf);
    if (idempotencyKey) h.set("Idempotency-Key", idempotencyKey);
  }

  const timed = withTimeout(signal, timeoutMs);
  try {
    let res: Response;
    try {
      res = await fetch(baseUrl + path, {
        // 默认携带同域会话 Cookie；服务端渲染调用公开接口时传 credentials: "omit"
        credentials: "include",
        ...rest,
        method,
        headers: h,
        body: body === undefined ? undefined : JSON.stringify(body),
        ...(timed.signal ? { signal: timed.signal } : {}),
      });
    } catch {
      // 断网、超时、调用方取消都走这里
      throw networkError(h.get("Accept-Language"));
    }
    if (!res.ok) {
      if (staffAuthMode === "PASSPORT" && isStaffSessionExpiry(path, res.status)) redirectToPassportSignIn();
      throw await toApiError(res, h.get("Accept-Language"));
    }
    if (res.status === 204) return undefined as T;
    // Spring 的 void 接口是 200 + 空响应体（不是 204）：操作已成功，不能按 JSON 解析报错（功能验证 #393）
    let text: string;
    try {
      text = await res.text();
    } catch {
      // 读响应体途中断开或超时
      throw networkError(h.get("Accept-Language"));
    }
    if (!text) return undefined as T;
    try {
      return JSON.parse(text) as T;
    } catch {
      // 成功状态码但不是 JSON（网关 / CDN 返回的 HTML 页等）：按统一错误抛，不把 SyntaxError 漏给页面
      throw invalidBodyError(res, h.get("Accept-Language"));
    }
  } finally {
    timed.done();
  }
}
