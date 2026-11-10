import { request, type RequestOptions } from "@yuanyuan/api-client";
import { DEFAULT_LOCALE } from "@/i18n/config";

/**
 * 数据获取边界（买家端前端架构 §3）：
 * - 服务端渲染的公开数据（商品、类目、搜索）：Next 服务端经内网调用后端公开接口，不携带用户会话，结果可缓存
 * - 个性化与写操作：浏览器直接调用同域 /api/buyer，由浏览器携带会话 Cookie；Next 服务端不代理用户会话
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

export const clientFetch = request;
