import { ApiError, networkError, toApiError } from "./errors";

/**
 * 统一 fetch 封装（两个前端共用）：
 * - 同域调用，浏览器自动携带 HttpOnly 会话 Cookie（credentials: "include"）
 * - 非 GET 请求带 X-XSRF-TOKEN（取自可读 Cookie XSRF-TOKEN；API 与鉴权规范 §7）
 * - 有副作用的 POST 可带 Idempotency-Key（§5）
 * - 失败统一抛 ApiError（code、message、traceId）
 * - 带 Accept-Language：调用方没给时取页面语言 <html lang>（买家端按 Cookie / 浏览器语言协商出的界面语言，管理后台为 zh-CN），
 *   后端按它选错误文案的语言（common I18nConfiguration，i18n-plan §4.1），两端同一语言
 */
export interface RequestOptions extends Omit<RequestInit, "body"> {
  body?: unknown;
  idempotencyKey?: string;
  /** 服务端渲染时传入后端内网地址；浏览器中留空走同域。 */
  baseUrl?: string;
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

export function newIdempotencyKey(): string {
  return crypto.randomUUID();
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
  const { body, idempotencyKey, baseUrl = "", headers, method = "GET", ...rest } = options;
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

  let res: Response;
  try {
    res = await fetch(baseUrl + path, {
      // 默认携带同域会话 Cookie；服务端渲染调用公开接口时传 credentials: "omit"
      credentials: "include",
      ...rest,
      method,
      headers: h,
      body: body === undefined ? undefined : JSON.stringify(body),
    });
  } catch {
    throw networkError(h.get("Accept-Language"));
  }
  if (!res.ok) throw await toApiError(res, h.get("Accept-Language"));
  if (res.status === 204) return undefined as T;
  // Spring 的 void 接口是 200 + 空响应体（不是 204）：操作已成功，不能按 JSON 解析报错（功能验证 #393）
  const text = await res.text();
  return (text ? JSON.parse(text) : undefined) as T;
}
