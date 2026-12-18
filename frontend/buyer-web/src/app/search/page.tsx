import type { Metadata } from "next";
import { redirect } from "next/navigation";
import { SearchClickTracker } from "@/components/catalog/search-click-tracker";
import { SearchResults } from "@/components/catalog/search-results";
import { EmptyState } from "@/components/ui/states";
import { catalogApi, parseCriteria, promotionParam, toApiQuery, type PageSearchParams, type SearchResponse } from "@/lib/catalog";
import { getTranslations } from "next-intl/server";

/** 搜索结果页：服务端渲染、不缓存（proxy 加 no-store），不被搜索引擎收录（买家端前端架构 §2、§7）。 */
export const dynamic = "force-dynamic";

export async function generateMetadata(): Promise<Metadata> {
  const t = await getTranslations("page.search");
  return { title: t("metaTitle"), robots: { index: false, follow: true } };
}

export default async function SearchPage({ searchParams }: { searchParams: Promise<PageSearchParams> }) {
  const t = await getTranslations("page.search");
  const sp = await searchParams;
  const criteria = parseCriteria(sp);
  const category = typeof sp.category === "string" && /^\d+$/.test(sp.category) ? sp.category : undefined;
  // 活动商品（购物车凑单提示 “Shop qualifying items”，变更 iteration-5 #760）：/search?promotion={id}
  const promotion = promotionParam(sp);
  let result: SearchResponse | undefined;
  if (criteria.q || category || promotion) {
    try {
      result = await catalogApi.search(toApiQuery(criteria, category, promotion));
    } catch {
      result = undefined;
    }
  }
  // 搜索词干预的跳转：后端只放行站内路径，这里再校验一次
  const target = result?.redirectUrl;
  if (target && target.startsWith("/") && !target.startsWith("//")) {
    redirect(target);
  }
  // 活动未生效或不存在：后端返回空结果且不带活动说明
  const promotionLabel = promotion ? result?.promotion?.label : undefined;
  const hidden = { ...(category ? { category } : {}), ...(promotion ? { promotion } : {}) };
  return (
    <section aria-labelledby="search-title" className="space-y-6">
      <h1 id="search-title" className="break-words font-display text-[28px] font-extrabold tracking-[-0.8px] md:text-4xl">
        {criteria.q ? <>{t("resultsFor", { q: criteria.q })}</> : promotionLabel ? t("itemsInThisPromotion", { label: promotionLabel }) : t("search")}
      </h1>
      {criteria.q && promotionLabel && <p className="text-sm text-ink-muted">{t("itemsInThisPromotion", { label: promotionLabel })}</p>}
      {!criteria.q && !category && !promotion ? (
        <EmptyState title={t("whatAreYouLookingFor")} description={t("enterAProductNameBrand")} />
      ) : result && promotion && !promotionLabel ? (
        <EmptyState title={t("promotionUnavailable")} description={t("promotionUnavailableHint")} />
      ) : result ? (
        <SearchClickTracker query={criteria.q ?? ""}>
          <SearchResults
            result={result}
            criteria={criteria}
            basePath="/search"
            list={{ id: "search_results", name: "Search results" }}
            hidden={hidden}
            categoryLink={(id) => `/search?${new URLSearchParams({ ...(criteria.q ? { q: criteria.q } : {}), ...(promotion ? { promotion } : {}), category: id })}`}
          />
        </SearchClickTracker>
      ) : (
        <EmptyState title={t("searchIsTemporarilyUnavailable")} description={t("pleaseTryAgainInA")} />
      )}
    </section>
  );
}
