import { formatMoney, type BuyerComponents } from "@yuanyuan/api-client";
import { serverFetchPublic, viewerCookie } from "./api";
import { DEFAULT_LOCALE } from "@/i18n/config";
import type { Translator } from "@/i18n/types";
import { SITE_BUSINESS_ZONE } from "@/lib/site";

/** 商品详情（GET /api/buyer/v1/product-families/{familyId}?v=）。id 一律字符串，不转 Number（雪花 id 超出安全整数）。 */
export type ProductPage = BuyerComponents["schemas"]["ProductPageView"];
export type ProductOffer = BuyerComponents["schemas"]["Offer"];
export type ProductPrice = BuyerComponents["schemas"]["Price"];
export type ProductRoute = BuyerComponents["schemas"]["Route"];
export type ProductSibling = BuyerComponents["schemas"]["Sibling"];

/** 详情页 URL 段 {familySlug}-{familyId}：按最后一个“-”拆分，familyId 必须是数字串。 */
export function parseProductSegment(segment: string): { familySlug: string; familyId: string } | null {
  const decoded = safeDecode(segment);
  const i = decoded.lastIndexOf("-");
  if (i <= 0) return null;
  const familyId = decoded.slice(i + 1);
  if (!/^\d{1,19}$/.test(familyId)) return null;
  return { familySlug: decoded.slice(0, i), familyId };
}

function safeDecode(s: string) {
  try {
    return decodeURIComponent(s);
  } catch {
    return s;
  }
}

function query(v?: string | null) {
  return v ? `?v=${encodeURIComponent(v)}` : "";
}

/**
 * 服务端取详情：不缓存（价格与可售按请求时刻计算，运营改价即时生效；后端同样返回 Cache-Control: no-cache）。
 * session 是买家会话 Cookie 的值，只用来判断测试商品等限定受众的商品能不能看（变更 iteration-5 #1056），不带其他 Cookie。
 */
export function fetchProductPage(familyId: string, v?: string | null, session?: string) {
  return serverFetchPublic<ProductPage>(`/api/buyer/v1/product-families/${familyId}${query(v)}`, {
    cache: "no-store",
    headers: viewerCookie(session),
  });
}

/** 路由判定（proxy 用）：slug、变体参数与状态，不含价格与库存。 */
export function fetchProductRoute(familyId: string, v?: string | null, session?: string) {
  return serverFetchPublic<ProductRoute>(`/api/buyer/v1/product-families/${familyId}/route${query(v)}`, {
    cache: "no-store",
    headers: viewerCookie(session),
  });
}

/** 划线价标注（价格模型“划线价规则”）：前期价标注 Was，核验的厂商建议价标注 MSRP。 */
export function strikeLabel(strikeType: string | undefined, t: Translator<"lib.product">): string | null {
  if (strikeType === "WAS_PRICE") return t("strike.WAS_PRICE");
  if (strikeType === "MSRP") return t("strike.MSRP");
  return null;
}

/** 限时价截止时间：按站点业务日时区展示（业务日口径），服务端与浏览器输出一致，避免水合不一致。 */
export function formatSaleEnds(iso: string, locale: string = DEFAULT_LOCALE, zone: string = SITE_BUSINESS_ZONE): string {
  return new Intl.DateTimeFormat(locale, {
    timeZone: zone,
    month: "short",
    day: "numeric",
    hour: "numeric",
    minute: "2-digit",
    timeZoneName: "short",
  }).format(new Date(iso));
}

export function money(m?: { amount?: string; currency?: string }, locale: string = DEFAULT_LOCALE): string {
  return m?.amount ? formatMoney({ amount: m.amount, currency: m.currency ?? "USD" }, locale) : "";
}

/** 页面展示用的主 offer：一期只有自营一个；优先可购买的。 */
export function primaryOffer(page: ProductPage): ProductOffer | undefined {
  const offers = page.offers ?? [];
  return offers.find((o) => o.purchasable) ?? offers[0];
}

export interface VariantChoice {
  value: string;
  href: string | null;
  selected: boolean;
  /** 有在售的变体（无在售标 unavailable） */
  available: boolean;
  /** 在售但加购判定不通过（缺货等），标 “Out of stock”（UAT E26，变更 iteration-5 #738） */
  outOfStock: boolean;
}

export interface VariantGroup {
  attrId: string;
  name: string;
  choices: VariantChoice[];
}

/**
 * 变体选择器：每个维度列出同款出现过的取值；点某个取值时，优先跳到“其他维度与当前相同”的变体，没有则跳到含该取值的第一个变体。
 * 链接是普通的 ?v= 地址（可分享、可抓取）。
 */
export function variantGroups(page: ProductPage): VariantGroup[] {
  const siblings = page.siblings ?? [];
  const current = new Map((page.variantAttrs ?? []).map((v) => [v.attrId ?? "", v.valueId ?? ""]));
  return (page.variantDimensions ?? []).map((dim) => {
    const attrId = dim.attrId ?? "";
    const values = new Map<string, string>();
    for (const s of siblings) {
      for (const v of s.variantAttrs ?? []) {
        if (v.attrId === attrId && v.valueId && !values.has(v.valueId)) values.set(v.valueId, v.value ?? "");
      }
    }
    const choices = [...values.entries()].map(([valueId, value]) => {
      const withValue = siblings.filter((s) => (s.variantAttrs ?? []).some((v) => v.attrId === attrId && v.valueId === valueId));
      const exact = withValue.find((s) =>
        (s.variantAttrs ?? []).every((v) => v.attrId === attrId || current.get(v.attrId ?? "") === v.valueId),
      );
      const target = exact ?? withValue[0];
      const selected = current.get(attrId) === valueId;
      const available = withValue.some((s) => s.onSale);
      // 可售看点击后会到的变体（与其他维度当前取值相同的那个）；没有精确匹配时看含该取值的任一变体
      const sellable = (exact ? [exact] : withValue).some((s) => s.onSale && s.sellable !== false);
      return {
        value,
        href: selected || !target?.url ? null : target.url,
        selected,
        available,
        outOfStock: available && !sellable,
      };
    });
    return { attrId, name: dim.name ?? "", choices };
  });
}

const SCHEMA_AVAILABILITY: Record<string, string> = {
  IN_STOCK: "https://schema.org/InStock",
  OUT_OF_STOCK: "https://schema.org/OutOfStock",
  DISCONTINUED: "https://schema.org/Discontinued",
};

/**
 * schema.org Product（商品领域页“URL 与 SEO”）：name、image、gtin、brand、sku 取产品（产品没有 sku 字段，用 productId；型号作 mpn），
 * offers.price 取当前有效价（隐藏价格不输出 price），availability 取可售标志。aggregateRating 只在有真实评价时输出（迭代 5 切片 5B，
 * 评分按款汇总，数据来自评价模块的公开接口）。
 */
export function productJsonLd(
  page: ProductPage,
  siteUrl: string,
  aggregateRating?: Record<string, unknown>,
): Record<string, unknown> {
  const abs = (u?: string) => (u ? new URL(u, siteUrl).toString() : undefined);
  const images = [page.mainImage, ...(page.media ?? []).map((m) => m.url)].filter((u): u is string => !!u);
  const offer = primaryOffer(page);
  const availability = SCHEMA_AVAILABILITY[page.availability ?? "OUT_OF_STOCK"] ?? SCHEMA_AVAILABILITY.OUT_OF_STOCK;
  const offerLd: Record<string, unknown> = {
    "@type": "Offer",
    url: abs(page.url),
    availability,
    itemCondition: "https://schema.org/NewCondition",
  };
  if (offer?.shopName) offerLd.seller = { "@type": "Organization", name: offer.shopName };
  if (offer?.price && !offer.priceHidden) {
    offerLd.price = offer.price.unitPrice?.amount;
    offerLd.priceCurrency = offer.price.unitPrice?.currency;
    if (offer.price.saleEndsAt) offerLd.priceValidUntil = offer.price.saleEndsAt.slice(0, 10);
  }
  return {
    "@context": "https://schema.org",
    "@type": "Product",
    name: page.title,
    image: [...new Set(images)].map(abs),
    sku: page.productId,
    ...(page.gtin ? { gtin: page.gtin } : {}),
    ...(page.modelNumber ? { mpn: page.modelNumber } : {}),
    ...(page.brandName ? { brand: { "@type": "Brand", name: page.brandName } } : {}),
    ...(page.bulletPoints?.length ? { description: page.bulletPoints.join(" ") } : {}),
    offers: offerLd,
    ...(aggregateRating ? { aggregateRating } : {}),
  };
}

/** 写进 <script type="application/ld+json">：转义 “<”，防止标题等商家内容提前闭合 script。 */
export function serializeJsonLd(data: unknown): string {
  return JSON.stringify(data).replace(/</g, "\\u003c");
}

export function siteUrl(): string {
  return process.env.SITE_URL ?? "http://localhost:3000";
}
