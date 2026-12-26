import { ApiError } from "@yuanyuan/api-client";
import { parseProductSegment, type ProductRoute } from "./product";

/**
 * 详情页状态码与规范地址（商品领域页“URL 与 SEO”、买家端前端架构 §7）。App Router 的页面只能给出 200 / 404 / 307 / 308，
 * 301 与 410 必须在 proxy 中决定，所以 proxy 先调后端的路由判定接口：
 * - 封禁（BLOCKED）→ 410
 * - 款不存在、URL 段不合法 → 404
 * - slug 与当前不一致 → 301 到当前 slug（保留有效的 v）；v 不属于该款 → 301 到款页
 * - 其余放行，由页面渲染（ACTIVE、RETIRED、全部下架都是 200）
 */
export type RouteDecision =
  | { type: "next"; noStore?: boolean }
  | { type: "redirect"; location: string }
  | { type: "gone" }
  | { type: "notFound" };

const DETAIL_PATH = /^\/p\/([^/]+)$/;

export function isProductPath(pathname: string): boolean {
  return DETAIL_PATH.test(pathname);
}

export async function decideProductRoute(
  pathname: string,
  search: URLSearchParams,
  fetchRoute: (familyId: string, v: string | null) => Promise<ProductRoute>,
): Promise<RouteDecision> {
  const m = DETAIL_PATH.exec(pathname);
  if (!m) return { type: "next" };
  const parsed = parseProductSegment(m[1]);
  if (!parsed) return { type: "notFound" };
  const v = search.get("v");

  let route: ProductRoute;
  try {
    route = await fetchRoute(parsed.familyId, v);
  } catch (e) {
    if (e instanceof ApiError && e.status === 404) return { type: "notFound" };
    // 后端暂时不可用：放行，由页面的错误边界处理，不把临时故障变成 404 / 410
    return { type: "next" };
  }
  if (route.status === "BLOCKED") return { type: "gone" };

  const vInvalid = v !== null && !route.requestedMatched;
  const slugMismatch = route.familySlug !== undefined && route.familySlug !== parsed.familySlug;
  // 测试商品的页面只给带测试标的会员看，不能进公共缓存
  if (!vInvalid && !slugMismatch) return route.testProduct ? { type: "next", noStore: true } : { type: "next" };

  const params = new URLSearchParams(search);
  params.delete("v");
  if (v !== null && !vInvalid) params.set("v", v);
  const qs = params.toString();
  return { type: "redirect", location: (route.canonicalUrl ?? pathname) + (qs ? `?${qs}` : "") };
}
