import Link from "next/link";
import { TrackEvent } from "@/components/consent/track-event";
import { EmptyState } from "@/components/ui/states";
import { itemListParams } from "@/lib/analytics";
import { MAX_PAGE, PAGE_SIZE, SORTS, toQuery, type Criteria, type Facet, type SearchResponse } from "@/lib/catalog";
import { ProductGrid } from "./product-card";

/**
 * 搜索结果与类目列表的共用主体（服务端渲染，不依赖客户端脚本）：左侧筛选栏是 GET 表单，
 * 排序与分页是普通链接 / 表单，键盘与读屏器可用；隐藏字段保留关键词与类目。
 */
export function SearchResults({
  result,
  criteria,
  basePath,
  hidden = {},
  categoryLink,
  list,
}: {
  result: SearchResponse;
  criteria: Criteria;
  basePath: string;
  hidden?: Record<string, string>;
  /** 类目分面的链接（类目页跳到子类目，搜索页按类目过滤）。 */
  categoryLink: (id: string) => string;
  /** 埋点 view_item_list 的列表标识（GA4 item_list_id / item_list_name；类目页带类目名）。 */
  list?: { id: string; name: string; category?: string };
}) {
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
  const categoryFacet = facets.find((f) => f.key === "category");
  const filterFacets = facets.filter((f) => f.key !== "category");

  return (
    <div className="grid gap-6 lg:grid-cols-[16rem_1fr]">
      {result.degraded && (
        <p role="status" className="rounded-control border border-line bg-surface-muted px-3 py-2 text-sm lg:col-span-2">
          Search is running in a limited mode. Results may be incomplete and some filters are unavailable.
        </p>
      )}
      <aside aria-label="Filters" className="space-y-4">
        {categoryFacet && (
          <nav aria-label="Categories">
            <h2 className="mb-2 font-semibold">Category</h2>
            <ul className="space-y-1">
              {(categoryFacet.buckets ?? []).map((b) => (
                <li key={b.value}>
                  <Link href={categoryLink(b.value!)} className="hover:underline">
                    {b.label} <span className="text-ink-muted">({b.count})</span>
                  </Link>
                </li>
              ))}
            </ul>
          </nav>
        )}
        <form method="get" action={basePath} className="space-y-4">
          {Object.entries(hidden).map(([k, v]) => (
            <input key={k} type="hidden" name={k} value={v} />
          ))}
          {criteria.q && <input type="hidden" name="q" value={criteria.q} />}
          <div>
            <label htmlFor="sort" className="mb-1 block font-semibold">
              Sort by
            </label>
            <select
              id="sort"
              name="sort"
              defaultValue={criteria.sort ?? "RELEVANCE"}
              className="w-full rounded-control border border-line px-2 py-1"
            >
              {SORTS.map((s) => (
                <option key={s.value} value={s.value}>
                  {s.label}
                </option>
              ))}
            </select>
          </div>
          <fieldset>
            <legend className="mb-1 font-semibold">Availability</legend>
            <label className="flex items-center gap-2">
              <input type="checkbox" name="inStock" value="true" defaultChecked={criteria.inStock} />
              In stock only
            </label>
          </fieldset>
          <fieldset>
            <legend className="mb-1 font-semibold">Price</legend>
            <div className="flex items-center gap-2">
              <label className="sr-only" htmlFor="minPrice">
                Minimum price
              </label>
              <input
                id="minPrice"
                name="minPrice"
                inputMode="decimal"
                placeholder="Min"
                defaultValue={criteria.minPrice}
                className="w-20 rounded-control border border-line px-2 py-1"
              />
              <span aria-hidden="true">–</span>
              <label className="sr-only" htmlFor="maxPrice">
                Maximum price
              </label>
              <input
                id="maxPrice"
                name="maxPrice"
                inputMode="decimal"
                placeholder="Max"
                defaultValue={criteria.maxPrice}
                className="w-20 rounded-control border border-line px-2 py-1"
              />
            </div>
          </fieldset>
          {filterFacets.map((f) => (
            <FacetGroup key={f.key} facet={f} criteria={criteria} />
          ))}
          <div className="flex items-center gap-3">
            <button type="submit" className="rounded-control bg-brand-600 px-4 py-2 font-medium text-white hover:bg-brand-700">
              Apply
            </button>
            <Link href={href({ brand: [], attr: [], minPrice: undefined, maxPrice: undefined, inStock: false, sort: undefined, page: 1 })} className="text-brand-600 hover:underline">
              Clear filters
            </Link>
          </div>
        </form>
      </aside>

      <section aria-labelledby="results-heading" className="space-y-4">
        <h2 id="results-heading" className="text-ink-muted" aria-live="polite">
          {total === 1 ? "1 result" : `${total} results`}
          {criteria.q && <> for &ldquo;{criteria.q}&rdquo;</>}
        </h2>
        {result.relaxedQuery && (
          <p role="note">No exact matches for &ldquo;{criteria.q}&rdquo;. Showing results that match some of your words.</p>
        )}
        {result.didYouMean && (
          <p>
            Did you mean{" "}
            <Link href={`/search?q=${encodeURIComponent(result.didYouMean)}`} className="font-medium text-brand-600 underline">
              {result.didYouMean}
            </Link>
            ?
          </p>
        )}
        {items.length === 0 ? (
          <EmptyState
            title="No results found"
            description="Try different keywords or remove some filters."
            action={{ label: "Browse categories", href: "/c" }}
          />
        ) : (
          <>
            {list && <TrackEvent event="view_item_list" params={itemListParams(list.id, list.name, items, list.category)} />}
            <ProductGrid items={items} label="Products" />
          </>
        )}
        {pages > 1 && (
          <nav aria-label="Pagination" className="flex items-center justify-between">
            {criteria.page > 1 ? (
              <Link href={href({ page: criteria.page - 1 })} rel="prev" className="text-brand-600 hover:underline">
                Previous
              </Link>
            ) : (
              <span />
            )}
            <span className="text-ink-muted">
              Page {criteria.page} of {pages}
            </span>
            {criteria.page < pages ? (
              <Link href={href({ page: criteria.page + 1 })} rel="next" className="text-brand-600 hover:underline">
                Next
              </Link>
            ) : (
              <span />
            )}
          </nav>
        )}
      </section>
    </div>
  );
}

function FacetGroup({ facet, criteria }: { facet: Facet; criteria: Criteria }) {
  const isBrand = facet.key === "brand";
  const isTag = facet.key === "tag";
  const attrId = facet.key?.startsWith("attr:") ? facet.key.slice(5) : undefined;
  if (!isBrand && !isTag && !attrId) return null;
  const field = isBrand ? "brand" : isTag ? "tag" : "attr";
  return (
    <fieldset>
      <legend className="mb-1 font-semibold">{facet.name}</legend>
      <ul className="space-y-1">
        {(facet.buckets ?? []).map((b) => {
          const value = isBrand || isTag ? b.value! : `${attrId}:${b.value}`;
          const checked = criteria[field].includes(value);
          return (
            <li key={value}>
              <label className="flex items-center gap-2">
                <input type="checkbox" name={field} value={value} defaultChecked={checked} />
                {b.label} <span className="text-ink-muted">({b.count})</span>
              </label>
            </li>
          );
        })}
      </ul>
    </fieldset>
  );
}
