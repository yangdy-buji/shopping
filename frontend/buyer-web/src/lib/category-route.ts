import { catalogApi, categoryIdFromSlug, findCategoryPath, type CategoryNode } from "./catalog";

/**
 * 类目页状态码（买家端页面 #2“不存在的类目返回 404”，UAT E9，变更 iteration-5 #736）：根布局有 loading.tsx（骨架屏流式输出），
 * 页面里的 notFound() 发生在响应头发出之后，状态码仍是 200（软 404）。所以和商品详情一样在 proxy 里先判定：
 * - URL 段取不到类目 id → 404
 * - 类目树里没有该 id → 404
 * - 类目树取不到（后端暂时不可用）→ 放行，由页面降级为“类目暂不可用”，不把临时故障变成 404
 * 类目树在进程内缓存 60 秒（与页面 fetch 的 revalidate 一致），避免每次请求都拉整棵树；缓存里找不到且缓存已超过 5 秒时重取一次，
 * 刚上线的类目不会被缓存误判为 404。
 */
export type CategoryDecision = { type: "next" } | { type: "notFound" };

const CATEGORY_PATH = /^\/c\/([^/]+)$/;
const TTL_MS = 60_000;
const RECHECK_MS = 5_000;

let cache: { tree: CategoryNode[]; at: number } | undefined;

export function isCategoryPath(pathname: string): boolean {
  return CATEGORY_PATH.test(pathname);
}

/** 测试用：清空进程内缓存。 */
export function resetCategoryCache() {
  cache = undefined;
}

async function categoryTree(now: number, fetchTree: () => Promise<CategoryNode[]>, maxAge: number): Promise<CategoryNode[]> {
  if (cache && now - cache.at < maxAge) return cache.tree;
  const tree = await fetchTree();
  cache = { tree, at: now };
  return tree;
}

export async function decideCategoryRoute(
  pathname: string,
  fetchTree: () => Promise<CategoryNode[]> = catalogApi.categories,
  now: number = Date.now(),
): Promise<CategoryDecision> {
  const m = CATEGORY_PATH.exec(pathname);
  if (!m) return { type: "next" };
  const id = categoryIdFromSlug(m[1]);
  if (!id) return { type: "notFound" };
  try {
    if (findCategoryPath(await categoryTree(now, fetchTree, TTL_MS), id)) return { type: "next" };
    return findCategoryPath(await categoryTree(now, fetchTree, RECHECK_MS), id) ? { type: "next" } : { type: "notFound" };
  } catch {
    return { type: "next" };
  }
}
