import type { BuyerComponents } from "@yuanyuan/api-client";
import { serverFetchPublic } from "./api";

type S = BuyerComponents["schemas"];
export type ItemCard = S["ItemCard"];
export type MoneyDto = S["MoneyDto"];
/** 划线价只在高于现价时展示：为空、为 0、等于或低于现价都不展示（cn-#130）。 */
export function hasStrikePrice(strike: MoneyDto | null | undefined, price: MoneyDto | null | undefined): strike is MoneyDto {
  return Number(strike?.amount ?? 0) > Number(price?.amount ?? 0);
}
export type SearchResponse = S["SearchResponse"];
export type Facet = S["Facet"];
export type HomeResponse = S["HomeResponse"];
export type Floor = S["Floor"];
export type CategoryNode = S["CategoryNode"];

/**
 * 首页圆形类目入口：顶层类目有带图的子类目时展开为子类目（入口更细、更像逛店，主流电商做法），否则用顶层自身；只取有图的。
 */
export function categoryEntries(categories: CategoryNode[]): CategoryNode[] {
  return categories
    .flatMap((c) => {
      const kids = (c.children ?? []).filter((k) => k.image);
      return kids.length > 0 ? kids : [c];
    })
    .filter((c) => c.image);
}

/** Next 页面的 searchParams（已 await）。 */
export type PageSearchParams = Record<string, string | string[] | undefined>;

/** 排序选项；文案在 lib.catalog.sorts.{value}。 */
export const SORTS = [{ value: "RELEVANCE" }, { value: "PRICE_ASC" }, { value: "PRICE_DESC" }, { value: "NEWEST" }, { value: "RATING" }] as const;

export const PAGE_SIZE = 24;
/** 与后端一致：页码 × 每页条数 ≤ 1000。 */
export const MAX_PAGE = Math.floor(1000 / PAGE_SIZE);

/**
 * 公开导购数据（服务端渲染，经内网调用后端，不带浏览器 Cookie；买家端前端架构 §3）：
 * 首页楼层与类目树缓存 60 秒，搜索结果不缓存。
 */
/** 首页首屏文案（后台“首屏文案”，变更 iteration-5 #1045）：都是纯文本；没配置时首页用内置文案。 */
export interface HomeHero {
  eyebrow?: string;
  titleLine1: string;
  titleLine2?: string;
  body?: string;
  ctaLabel?: string;
  ctaLink?: string;
}

/** 后端已校验过；这里再守一遍长度与链接（首页接口经 CDN 缓存，前端不信任任何要渲染成 href 的值）。 */
export function parseHomeHero(h: unknown): HomeHero | undefined {
  if (!h || typeof h !== "object") return undefined;
  const o = h as Record<string, unknown>;
  const line = (v: unknown, max: number) => (typeof v === "string" && v.trim() && v.trim().length <= max ? v.trim() : undefined);
  const titleLine1 = line(o.titleLine1, 80);
  if (!titleLine1) return undefined;
  const link = typeof o.ctaLink === "string" ? o.ctaLink.trim() : "";
  const safe = (link.startsWith("/") && !link.startsWith("//") && !link.startsWith("/\\")) || /^https:\/\/./i.test(link);
  return {
    titleLine1,
    eyebrow: line(o.eyebrow, 40),
    titleLine2: line(o.titleLine2, 80),
    body: line(o.body, 240),
    ctaLabel: line(o.ctaLabel, 40),
    ctaLink: safe ? link : undefined,
  };
}

export const catalogApi = {
  home: () => serverFetchPublic<HomeResponse>("/api/buyer/v1/catalog/home", { next: { revalidate: 60 } }),
  categories: () => serverFetchPublic<CategoryNode[]>("/api/buyer/v1/catalog/categories", { next: { revalidate: 60 } }),
  search: (query: URLSearchParams) =>
    serverFetchPublic<SearchResponse>(`/api/buyer/v1/catalog/search?${query.toString()}`, { cache: "no-store" }),
};

function all(v: string | string[] | undefined): string[] {
  if (v === undefined) return [];
  return (Array.isArray(v) ? v : [v]).filter((s) => s !== "");
}

function one(v: string | string[] | undefined): string | undefined {
  return all(v)[0];
}

/** 页面查询参数中可传给后端的筛选项（q、brand、attr、价格、有货、排序、页码）。 */
export interface Criteria {
  q?: string;
  brand: string[];
  attr: string[];
  /** 标签筛选（变更 iteration-5 #481），后端只接受买家可见的标签。 */
  tag: string[];
  minPrice?: string;
  maxPrice?: string;
  inStock: boolean;
  sort?: string;
  page: number;
}

export function parseCriteria(sp: PageSearchParams): Criteria {
  const page = Number.parseInt(one(sp.page) ?? "1", 10);
  const sort = one(sp.sort);
  const price = (v?: string) => (v && /^\d+(\.\d{1,2})?$/.test(v) ? v : undefined);
  let minPrice = price(one(sp.minPrice));
  let maxPrice = price(one(sp.maxPrice));
  // min > max 自动交换并回显到输入框与筛选标签（主流做法；后端 SearchQuery 同样交换，变更 iteration-5 #737，UAT E13）
  if (minPrice && maxPrice && Number(minPrice) > Number(maxPrice)) [minPrice, maxPrice] = [maxPrice, minPrice];
  return {
    q: one(sp.q)?.trim().slice(0, 128) || undefined,
    brand: all(sp.brand).filter((b) => /^\d+$/.test(b)),
    attr: all(sp.attr).filter((a) => /^\d+:\d+$/.test(a)),
    tag: all(sp.tag).filter((t) => /^[a-z0-9_.]{1,96}$/.test(t)),
    minPrice,
    maxPrice,
    inStock: one(sp.inStock) === "true",
    sort: SORTS.some((s) => s.value === sort) ? sort : undefined,
    page: Number.isFinite(page) && page >= 1 ? Math.min(page, MAX_PAGE) : 1,
  };
}

/** 有任何筛选或排序（类目页据此 noindex）。 */
export function hasRefinements(c: Criteria): boolean {
  return !!(c.q || c.brand.length || c.attr.length || c.tag.length || c.minPrice || c.maxPrice || c.inStock || c.sort);
}

/** 页面 URL 的查询串（不含类目；page 为 1 时省略）。 */
export function toQuery(c: Criteria, overrides: Partial<Criteria> = {}): URLSearchParams {
  const m = { ...c, ...overrides };
  const p = new URLSearchParams();
  if (m.q) p.set("q", m.q);
  m.brand.forEach((b) => p.append("brand", b));
  m.attr.forEach((a) => p.append("attr", a));
  m.tag.forEach((t) => p.append("tag", t));
  if (m.minPrice) p.set("minPrice", m.minPrice);
  if (m.maxPrice) p.set("maxPrice", m.maxPrice);
  if (m.inStock) p.set("inStock", "true");
  if (m.sort) p.set("sort", m.sort);
  if (m.page > 1) p.set("page", String(m.page));
  return p;
}

/** 活动商品筛选参数 promotion（变更 iteration-5 #760）：只接受数字 id，其他忽略。 */
export function promotionParam(sp: PageSearchParams): string | undefined {
  const v = one(sp.promotion);
  return v && /^\d{1,19}$/.test(v) ? v : undefined;
}

/** 后端搜索接口的查询串。 */
export function toApiQuery(c: Criteria, categoryId?: string, promotionId?: string): URLSearchParams {
  const p = toQuery(c, { page: 1 });
  if (categoryId) p.set("categoryId", categoryId);
  if (promotionId) p.set("promotion", promotionId);
  p.set("page", String(c.page));
  p.set("size", String(PAGE_SIZE));
  return p;
}

/** 商品详情页地址：/p/{slug}-{familyId}?v={productId}（买家端前端架构 §7）。 */
export function productHref(item: Pick<ItemCard, "slug" | "familyId" | "productId">): string {
  return `/p/${item.slug ?? "item"}-${item.familyId}?v=${item.productId}`;
}

export function categoryHref(c: Pick<CategoryNode, "slug" | "id">): string {
  return `/c/${c.slug ?? "category"}-${c.id}`;
}

/** 从 /c/{slug}-{id} 的路径段取类目 id。 */
export function categoryIdFromSlug(segment: string): string | undefined {
  const m = /-(\d+)$/.exec(segment) ?? /^(\d+)$/.exec(segment);
  return m?.[1];
}

/** 在类目树中找到节点及其祖先路径（面包屑）。 */
export function findCategoryPath(tree: CategoryNode[], id: string): CategoryNode[] | undefined {
  for (const node of tree) {
    if (node.id === id) return [node];
    const sub = findCategoryPath(node.children ?? [], id);
    if (sub) return [node, ...sub];
  }
  return undefined;
}

/**
 * 列表卡片该显示什么（变更 iteration-5 #690）：一键加购 / 选规格 / 都不显示（无货、多卖家、含非实物、缺 offer）。
 * 放在普通模块而不是 "use client" 文件里：商品卡是服务端组件，服务端不能调用客户端模块导出的函数（#694）。
 */
export function quickAddMode(item: {
  lowestOfferId?: string;
  inStock?: boolean;
  variantCount?: number;
  offerCount?: number;
  fulfillmentTypes?: string[];
}): "add" | "options" | null {
  if (!item.inStock || !item.lowestOfferId) return null;
  // 服务券、数字凭证的购买前条款（不可退、查看后不退）须在详情页看到，不在列表直接加购
  const physicalOnly = (item.fulfillmentTypes ?? []).length > 0 && item.fulfillmentTypes!.every((f) => f === "PHYSICAL");
  if (!physicalOnly) return null;
  if ((item.variantCount ?? 1) > 1) return "options";
  if ((item.offerCount ?? 1) > 1) return null;
  return "add";
}
