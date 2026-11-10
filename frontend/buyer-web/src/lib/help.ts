import { ApiError, type BuyerComponents } from "@yuanyuan/api-client";
import { serverFetchPublic } from "./api";

type S = BuyerComponents["schemas"];
export type HelpArticleSummary = S["HelpArticleSummary"];
export type HelpArticle = S["HelpArticle"];

/** 帮助中心（公开；服务端渲染。发布时按标签失效，失效失败时最迟 60 秒可见，买家端 #20，变更 iteration-5 #243、#526）。 */
export const helpApi = {
  list: () => serverFetchPublic<HelpArticleSummary[]>("/api/buyer/v1/help/articles", { next: { revalidate: 60, tags: ["cms:help"] } }),
  /** 不存在或已下线返回 null。 */
  get: async (slug: string): Promise<HelpArticle | null> => {
    try {
      return await serverFetchPublic<HelpArticle>(`/api/buyer/v1/help/articles/${encodeURIComponent(slug)}`, {
        next: { revalidate: 60, tags: ["cms:help", `cms:help:${slug}`] },
      });
    } catch (e) {
      if (e instanceof ApiError && e.status === 404) return null;
      throw e;
    }
  },
};

/** 目录按分组（保持后端顺序）。 */
export function groupArticles(items: HelpArticleSummary[], general: string): { category: string; items: HelpArticleSummary[] }[] {
  const groups = new Map<string, HelpArticleSummary[]>();
  for (const item of items) {
    const key = item.category ?? general;
    groups.set(key, [...(groups.get(key) ?? []), item]);
  }
  return [...groups].map(([category, list]) => ({ category, items: list }));
}
