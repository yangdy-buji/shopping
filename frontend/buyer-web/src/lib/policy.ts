import type { BuyerComponents } from "@yuanyuan/api-client";
import { serverFetchPublic } from "./api";

export type PolicyPageResponse = BuyerComponents["schemas"]["PolicyPageResponse"];

export const policyCacheTag = (slug: string) => `cms:policy:${slug}`;

/**
 * 政策页当前生效版本（公开）：缓存 60 秒，发布时按标签失效（变更 iteration-5 #526）。
 * 任何失败都返回 null，页面回退静态内容：法律页面不能因为后端抖动而打不开。
 */
export async function fetchPolicyPage(slug: string): Promise<PolicyPageResponse | null> {
  try {
    const page = await serverFetchPublic<PolicyPageResponse>(`/api/buyer/v1/policies/${encodeURIComponent(slug)}`, {
      next: { revalidate: 60, tags: [policyCacheTag(slug)] },
    });
    return typeof page?.body === "string" && typeof page?.effectiveAt === "string" ? page : null;
  } catch {
    return null;
  }
}
