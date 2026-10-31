import { request, type RequestOptions } from "@yuanyuan/api-client";

/**
 * 数据获取边界（买家端前端架构 §3）：
 * - 服务端渲染的公开数据（商品、类目、搜索）：Next 服务端经内网调用后端公开接口，不携带用户会话，结果可缓存
 * - 个性化与写操作：浏览器直接调用同域 /api/buyer，由浏览器携带会话 Cookie；Next 服务端不代理用户会话
 */
export function serverFetchPublic<T>(path: string, options: Omit<RequestOptions, "baseUrl" | "credentials"> = {}) {
  const baseUrl = process.env.API_INTERNAL_URL ?? "http://localhost:8080";
  return request<T>(path, { ...options, baseUrl, credentials: "omit" });
}

export const clientFetch = request;
