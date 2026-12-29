import { ApiError } from "@yuanyuan/api-client";
import type { Metadata } from "next";
import { getTranslations } from "next-intl/server";
import { cookies } from "next/headers";
import { notFound } from "next/navigation";
import { cache } from "react";
import { ProductDetail } from "@/components/product/product-detail";
import { ProductUnavailable } from "@/components/product/product-unavailable";
import { SESSION_COOKIE } from "@/lib/api";
import { fetchProductPage, parseProductSegment, type ProductPage } from "@/lib/product";
import { fetchRatingSummary } from "@/lib/reviews";
import { getSiteSettings, getStoreFreeShipping } from "@/lib/site";

/**
 * 商品详情（买家端页面清单 #4；URL /p/{familySlug}-{familyId}?v={productId}）。
 * 渲染：服务端动态渲染（读取 ?v= 即为动态页），每次请求向后端取当前有效价与可售，运营改价下一次刷新即见新价；
 * 301 / 410 / 404 由 proxy 先行判定，这里只兜底（proxy 判定后数据又变化的极短窗口）。
 */
interface Props {
  params: Promise<{ slug: string }>;
  searchParams: Promise<{ v?: string | string[] }>;
}

/** generateMetadata 与页面在同一次请求内共用一次后端调用。 */
const loadPage = cache(async (familyId: string, v: string | null) =>
  fetchProductPage(familyId, v, (await cookies()).get(SESSION_COOKIE)?.value),
);

type Loaded = { kind: "ok"; page: ProductPage } | { kind: "gone" };

async function load({ params, searchParams }: Props): Promise<Loaded> {
  const { slug } = await params;
  const { v } = await searchParams;
  const parsed = parseProductSegment(slug);
  if (!parsed) notFound();
  try {
    return { kind: "ok", page: await loadPage(parsed.familyId, typeof v === "string" ? v : null) };
  } catch (e) {
    if (e instanceof ApiError && e.status === 404) notFound();
    if (e instanceof ApiError && e.status === 410) return { kind: "gone" };
    throw e;
  }
}

export async function generateMetadata(props: Props): Promise<Metadata> {
  const loaded = await load(props);
  if (loaded.kind === "gone") {
    const tm = await getTranslations("page.p.slug");
    return { title: tm("metaGoneTitle"), robots: { index: false } };
  }
  const { page } = loaded;
  const description = page.bulletPoints?.length ? page.bulletPoints.join(" ").slice(0, 300) : undefined;
  return {
    title: page.title,
    description,
    // 测试商品不收录
    robots: page.testProduct ? { index: false, follow: false } : undefined,
    // 变体页的 canonical 指向款页（不带变体参数）
    alternates: { canonical: page.canonicalUrl },
    openGraph: {
      type: "website",
      title: page.title,
      url: page.canonicalUrl,
      images: page.mainImage ? [{ url: page.mainImage }] : undefined,
    },
  };
}

export default async function ProductPageRoute(props: Props) {
  const loaded = await load(props);
  if (loaded.kind === "gone") return <ProductUnavailable />;
  const [summary, freeShipping, settings] = await Promise.all([
    loaded.page.familyId ? fetchRatingSummary(loaded.page.familyId) : Promise.resolve(null),
    getStoreFreeShipping(),
    getSiteSettings(),
  ]);
  return <ProductDetail page={loaded.page} ratingSummary={summary} freeShipping={freeShipping} taxInclusive={settings.site.taxInclusive} china={settings.site.country === "CN"} servicePhone={settings.footer.servicePhone} />;
}
