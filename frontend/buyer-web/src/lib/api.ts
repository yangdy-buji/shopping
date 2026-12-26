import { request, type RequestOptions } from "@yuanyuan/api-client";
import { DEFAULT_LOCALE } from "@/i18n/config";

/**
 * 数据获取边界（买家端前端架构 §3）：
 * - 服务端渲染的公开数据（商品、类目、搜索）：Next 服务端经内网调用后端公开接口，不携带用户会话，结果可缓存
 * - 个性化与写操作：浏览器直接调用同域 /api/buyer，由浏览器携带会话 Cookie；Next 服务端不代理用户会话，
 *   唯一例外是商品详情的可见性判断（viewerCookie）
 */
export function serverFetchPublic<T>(
  path: string,
  options: Omit<RequestOptions, "baseUrl" | "credentials"> & { locale?: string } = {},
) {
  const baseUrl = process.env.API_INTERNAL_URL ?? "http://localhost:8080";
  const { locale = DEFAULT_LOCALE, headers, ...rest } = options;
  // 服务端渲染：Accept-Language 用解析出的界面语言（只有一种语言时是常量，结果仍可缓存），不透传浏览器请求头
  const h = new Headers(headers);
  if (!h.has("Accept-Language")) h.set("Accept-Language", locale);
  return request<T>(path, { ...rest, headers: h, baseUrl, credentials: "omit" });
}

/** 买家会话 Cookie 名（与后端 ClientHeaders.BUYER_SESSION_COOKIE 一致）。 */
export const SESSION_COOKIE = "SHOP_SID";

/**
 * 服务端请求带上买家会话：只用于商品详情（测试商品只有带测试标的会员能看，变更 iteration-5 #1056），且必须 cache: "no-store"。
 * 只转发会话这一个 Cookie；值含非法字符时按未登录处理，避免拼出别的 Cookie。
 */
export function viewerCookie(session?: string): Record<string, string> {
  return session && /^[A-Za-z0-9_.=+/-]+$/.test(session) ? { Cookie: `${SESSION_COOKIE}=${session}` } : {};
}

export const clientFetch = request;
