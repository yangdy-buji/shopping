import clsx from "clsx";
import Link from "next/link";
import { TrackEvent } from "@/components/consent/track-event";
import { DetailsDismiss } from "@/components/ui/details-dismiss";
import { EmptyState } from "@/components/ui/states";
import { itemListParams } from "@/lib/analytics";
import { MAX_PAGE, PAGE_SIZE, SORTS, toQuery, type Criteria, type Facet, type SearchResponse } from "@/lib/catalog";
import { ProductGrid } from "./product-card";
import { SortSelect } from "./sort-select";
import { useTranslations } from "next-intl";
import type { Translator } from "@/i18n/types";

const PILL = "inline-flex min-h-11 items-center gap-2 rounded-full px-4 text-sm";
const CHECK = "h-4 w-4 accent-brand-600";

/**
 * 搜索结果与类目列表的共用主体（服务端渲染，不依赖客户端脚本；VS Mall 改版 #628）：
 * 顶部筛选条 = “Filters” 抽屉（原生 details，GET 表单承载全部分面、价格、有货）+ 已选条件（逐个移除的链接）+ 结果数 + 排序；
 * 商品每行 3 个（窄屏 2 个）。排序与分页是普通链接 / 表单，键盘与读屏器可用；隐藏字段保留关键词、类目与其他条件。
 */
export function SearchResults({
  result,
  criteria,
  basePath,
  hidden = {},
  categoryLink,
  showCategoryFacet = true,
  list,
}: {
  result: SearchResponse;
  criteria: Criteria;
  basePath: string;
  hidden?: Record<string, string>;
  /** 类目分面的链接（类目页跳到子类目，搜索页按类目过滤）。 */
  categoryLink: (id: string) => string;
  /** 类目页的子类目已在横幅里列出时不再重复（false）。 */
  showCategoryFacet?: boolean;
  /** 埋点 view_item_list 的列表标识（GA4 item_list_id / item_list_name；类目页带类目名）。 */
  list?: { id: string; name: string; category?: string };
}) {
  const tcat = useTranslations("lib.catalog");
  const t = useTranslations("catalog.searchResults");
  const total = result.total ?? 0;
  const items = result.items ?? [];
  const pages = Math.min(Math.max(1, Math.ceil(total / PAGE_SIZE)), MAX_PAGE);
  const href = (overrides: Partial<Criteria>) => {
    const p = toQuery(criteria, overrides);
    Object.entries(hidden).forEach(([k, v]) => p.set(k, v));
    const s = p.toString();
    return s ? `${basePath}?${s}` : basePath;
  };
  const facets = result.facets ?? [];
  const categoryFacet = showCategoryFacet ? facets.find((f) => f.key === "category") : undefined;
  // 只有一个选项的筛选组不显示（如全店只有一个品牌）：选不选结果都一样，只是摆设（买家视角 review 2026-12-22，cn-#84）；
  // 已经选中的仍显示，方便取消
  const filterFacets = facets.filter((f) => f.key !== "category" && ((f.buckets ?? []).length > 1 || isFacetActive(f.key, criteria)));
  const chips = activeChips(criteria, filterFacets, t);
  const activeCount = chips.length;
  const filtered = !!(criteria.brand.length || criteria.attr.length || criteria.tag.length || criteria.minPrice || criteria.maxPrice || criteria.inStock);

  return (
    <div className="space-y-6">
      {result.degraded && (
        <p role="status" className="rounded-[var(--radius-control)] border border-line bg-surface px-3 py-2 text-sm">{t("searchIsRunningInA")}</p>
      )}

      <div className="flex flex-wrap items-center justify-between gap-3 py-2">
        <div className="flex flex-wrap items-center gap-2.5">
          <details className="group relative">
            <summary
              className={clsx(
                PILL,
                "cursor-pointer list-none border-[1.5px] border-brand-600 bg-surface font-semibold text-brand-600 hover:bg-brand-50 [&::-webkit-details-marker]:hidden",
              )}
              data-testid="filters-toggle"
            >
              <svg width="16" height="16" viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth="2" strokeLinecap="round" aria-hidden="true">
                <path d="M4 6h16M7 12h10M10 18h4" />
              </svg>
              {t("filters")}
              {activeCount > 0 && <span className="rounded-full bg-brand-600 px-2 text-xs text-white">{activeCount}</span>}
            </summary>
            <DetailsDismiss />
            <aside
              aria-label={t("filters")}
              className="z-20 mt-3 w-[min(22rem,calc(100vw-2rem))] space-y-5 rounded-[var(--radius-card)] border border-line bg-surface p-5 shadow-[0_8px_32px_rgba(58,42,34,0.12)] md:absolute md:left-0 md:top-full"
            >
              {categoryFacet && (
                <nav aria-label={t("categories")}>
                  <h2 className="mb-2 text-[15px] font-bold">{t("category")}</h2>
                  <ul className="space-y-1.5">
                    {(categoryFacet.buckets ?? []).map((b) => (
                      <li key={b.value}>
                        <Link href={categoryLink(b.value!)} className="text-ink hover:text-brand-700 hover:underline">
                          {b.label} <span className="text-ink-muted">({b.count})</span>
                        </Link>
                      </li>
                    ))}
                  </ul>
                </nav>
              )}
              <form method="get" action={basePath} className="space-y-5">
                {Object.entries(hidden).map(([k, v]) => (
                  <input key={k} type="hidden" name={k} value={v} />
                ))}
                {criteria.q && <input type="hidden" name="q" value={criteria.q} />}
                {criteria.sort && <input type="hidden" name="sort" value={criteria.sort} />}
                <fieldset>
                  <legend className="mb-2 text-[15px] font-bold">{t("availability")}</legend>
                  <label className="flex items-center gap-2">
                    <input type="checkbox" name="inStock" value="true" defaultChecked={criteria.inStock} className={CHECK} />{t("inStockOnly")}</label>
                </fieldset>
                <fieldset>
                  <legend className="mb-2 text-[15px] font-bold">{t("price")}</legend>
                  <div className="flex items-center gap-2">
                    <label className="sr-only" htmlFor="minPrice">{t("minimumPrice")}</label>
                    <input
                      id="minPrice"
                      name="minPrice"
                      inputMode="decimal"
                      placeholder={t("min")}
                      defaultValue={criteria.minPrice}
                      className="h-11 w-24 rounded-[var(--radius-control)] border border-line bg-surface px-3"
                    />
                    <span aria-hidden="true">–</span>
                    <label className="sr-only" htmlFor="maxPrice">{t("maximumPrice")}</label>
                    <input
                      id="maxPrice"
                      name="maxPrice"
                      inputMode="decimal"
                      placeholder={t("max")}
                      defaultValue={criteria.maxPrice}
                      className="h-11 w-24 rounded-[var(--radius-control)] border border-line bg-surface px-3"
                    />
                  </div>
                </fieldset>
                {filterFacets.map((f) => (
                  <FacetGroup key={f.key} facet={f} criteria={criteria} />
                ))}
                <div className="flex items-center gap-4">
                  <button type="submit" className="h-11 rounded-full bg-brand-600 px-6 font-bold text-white transition-colors duration-150 hover:bg-brand-700">{t("apply")}</button>
                  <Link href={href({ brand: [], attr: [], tag: [], minPrice: undefined, maxPrice: undefined, inStock: false, sort: undefined, page: 1 })} className="font-semibold text-brand-600 hover:underline">{t("clearFilters")}</Link>
                </div>
              </form>
            </aside>
          </details>
          {chips.length > 0 && (
            <ul className="flex flex-wrap gap-2.5" aria-label={t("activeFilters")}>
              {chips.map((c) => (
                <li key={c.key}>
                  <Link href={href({ ...c.remove, page: 1 })} className={clsx(PILL, "bg-brand-50 font-semibold text-brand-700 hover:underline")}>
                    <span className="sr-only">{t("removeFilter")}</span>
                    {c.label}
                    <span aria-hidden="true">✕</span>
                  </Link>
                </li>
              ))}
            </ul>
          )}
          <h2 id="results-heading" className="ml-1.5 text-sm font-normal text-ink-muted" aria-live="polite">
            {total === 1 ? t("n1Result") : t("nResults", { total: String(total) })}
            {criteria.q && <>{t("for", { q: criteria.q })}</>}
          </h2>
        </div>
        <form method="get" action={basePath} className="flex items-center gap-2.5">
          {Object.entries(hidden).map(([k, v]) => (
            <input key={k} type="hidden" name={k} value={v} />
          ))}
          {[...toQuery(criteria, { sort: undefined, page: 1 }).entries()].map(([k, v], i) => (
            <input key={`${k}-${v}-${i}`} type="hidden" name={k} value={v} />
          ))}
          <label htmlFor="sort" className="text-sm font-semibold">{t("sortBy")}</label>
          <SortSelect
            id="sort"
            name="sort"
            defaultValue={criteria.sort ?? "RELEVANCE"}
            options={SORTS.map((s) => ({ value: s.value, label: tcat(`sorts.${s.value}`) }))}
            applyLabel={t("apply")}
          />
        </form>
      </div>

      <section aria-labelledby="results-heading" className="space-y-6">
        {result.relaxedQuery && (
          <p role="note">{t("noExactMatchesForShowing", { q: criteria.q ?? "" })}</p>
        )}
        {result.didYouMean && (
          <p>{t.rich("didYouMean", { link: () => <Link href={`/search?q=${encodeURIComponent(result.didYouMean!)}`} className="font-medium text-brand-600 underline">
              {result.didYouMean}
            </Link> })}</p>
        )}
        {items.length === 0 ? (
          // 类目页没有关键词：不提示“换关键词”（验收 2026-12-17）；有筛选时引导清除筛选，没有筛选时说明该类目暂无商品
          criteria.q ? (
            <EmptyState
              title={t("noResultsFound")}
              description={t("tryDifferentKeywordsOrRemove")}
              action={{ label: t("browseCategories"), href: "/c" }}
            />
          ) : filtered ? (
            <EmptyState
              title={t("noProductsMatchFilters")}
              description={t("removeSomeFilters")}
              action={{ label: t("clearFilters"), href: href({ brand: [], attr: [], tag: [], minPrice: undefined, maxPrice: undefined, inStock: false, page: 1 }) }}
            />
          ) : (
            <EmptyState
              title={t("noProductsHereYet")}
              description={t("checkBackSoon")}
              action={{ label: t("browseCategories"), href: "/c" }}
            />
          )
        ) : (
          <>
            {list && <TrackEvent event="view_item_list" params={itemListParams(list.id, list.name, items, list.category)} />}
            <ProductGrid items={items} label={t("products")} />
          </>
        )}
        {pages > 1 && (
          <nav aria-label={t("pagination")} className="flex items-center justify-between pt-4">
            {criteria.page > 1 ? (
              <Link href={href({ page: criteria.page - 1 })} rel="prev" className="inline-flex h-11 items-center rounded-full border-[1.5px] border-brand-600 bg-surface px-6 font-bold text-brand-600 hover:bg-brand-50">{t("previous")}</Link>
            ) : (
              <span />
            )}
            <span className="text-sm text-ink-muted">{t("pageOf", { page: String(criteria.page), pages: String(pages) })}
            </span>
            {criteria.page < pages ? (
              <Link href={href({ page: criteria.page + 1 })} rel="next" className="inline-flex h-11 items-center rounded-full border-[1.5px] border-brand-600 bg-surface px-6 font-bold text-brand-600 hover:bg-brand-50">{t("next")}</Link>
            ) : (
              <span />
            )}
          </nav>
        )}
      </section>
    </div>
  );
}

type Chip = { key: string; label: string; remove: Partial<Criteria> };

/** 已选条件（品牌、属性、标签按分面取名称，取不到用原值；价格与有货）：每个都给出“去掉这一项”的条件。 */
function activeChips(criteria: Criteria, facets: Facet[], t: Translator<"catalog.searchResults">): Chip[] {
  const label = (key: string, value: string) =>
    facets.find((f) => f.key === key)?.buckets?.find((b) => b.value === value)?.label ?? value;
  const chips: Chip[] = [];
  for (const b of criteria.brand) chips.push({ key: `brand-${b}`, label: label("brand", b), remove: { brand: criteria.brand.filter((x) => x !== b) } });
  for (const a of criteria.attr) {
    const [attrId, valueId] = a.split(":");
    chips.push({ key: `attr-${a}`, label: label(`attr:${attrId}`, valueId), remove: { attr: criteria.attr.filter((x) => x !== a) } });
  }
  for (const g of criteria.tag) chips.push({ key: `tag-${g}`, label: label("tag", g), remove: { tag: criteria.tag.filter((x) => x !== g) } });
  if (criteria.minPrice || criteria.maxPrice) {
    const text = criteria.minPrice && criteria.maxPrice
      ? t("priceBetween", { min: criteria.minPrice, max: criteria.maxPrice })
      : criteria.minPrice
        ? t("priceFrom", { min: criteria.minPrice })
        : t("priceUpTo", { max: criteria.maxPrice ?? "" });
    chips.push({ key: "price", label: text, remove: { minPrice: undefined, maxPrice: undefined } });
  }
  if (criteria.inStock) chips.push({ key: "inStock", label: t("inStockOnly"), remove: { inStock: false } });
  return chips;
}

/** 这个筛选组当前是否有选中的值。 */
function isFacetActive(key: string | undefined, criteria: Criteria): boolean {
  if (key === "brand") return criteria.brand.length > 0;
  if (key === "tag") return criteria.tag.length > 0;
  if (key?.startsWith("attr:")) return criteria.attr.some((a) => a.startsWith(`${key.slice(5)}:`));
  return false;
}

function FacetGroup({ facet, criteria }: { facet: Facet; criteria: Criteria }) {
  const t = useTranslations("catalog.searchResults");
  const isBrand = facet.key === "brand";
  const isTag = facet.key === "tag";
  const attrId = facet.key?.startsWith("attr:") ? facet.key.slice(5) : undefined;
  if (!isBrand && !isTag && !attrId) return null;
  const field = isBrand ? "brand" : isTag ? "tag" : "attr";
  return (
    <fieldset>
      <legend className="mb-2 text-[15px] font-bold">{isBrand ? t("brand") : isTag ? t("highlights") : facet.name}</legend>
      <ul className="space-y-1.5">
        {(facet.buckets ?? []).map((b) => {
          const value = isBrand || isTag ? b.value! : `${attrId}:${b.value}`;
          const checked = criteria[field].includes(value);
          return (
            <li key={value}>
              <label className="flex items-center gap-2">
                <input type="checkbox" name={field} value={value} defaultChecked={checked} className={CHECK} />
                {b.label} <span className="text-ink-muted">({b.count})</span>
              </label>
            </li>
          );
        })}
      </ul>
    </fieldset>
  );
}
