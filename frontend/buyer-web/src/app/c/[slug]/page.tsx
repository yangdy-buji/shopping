import type { Metadata } from "next";
import Link from "next/link";
import { notFound } from "next/navigation";
import { SearchResults } from "@/components/catalog/search-results";
import { breadcrumbJsonLd, JsonLd } from "@/components/seo/json-ld";
import { EmptyState } from "@/components/ui/states";
import {
  catalogApi,
  categoryHref,
  categoryIdFromSlug,
  findCategoryPath,
  hasRefinements,
  parseCriteria,
  toApiQuery,
  type CategoryNode,
  type PageSearchParams,
  type SearchResponse,
} from "@/lib/catalog";
import { getTranslations } from "next-intl/server";

/**
 * 类目列表页 /c/{slug}-{categoryId}（买家端页面 #2）：服务端渲染；canonical 只保留类目与页码，
 * 带筛选或排序的组合页 noindex（搜索与导购“SEO 与 sitemap”）。不存在的类目返回 404。
 */
type Props = { params: Promise<{ slug: string }>; searchParams: Promise<PageSearchParams> };

async function loadPath(slug: string): Promise<CategoryNode[] | null | undefined> {
  const id = categoryIdFromSlug(slug);
  if (!id) return null;
  try {
    return findCategoryPath(await catalogApi.categories(), id) ?? null;
  } catch {
    return undefined;
  }
}

export async function generateMetadata({ params, searchParams }: Props): Promise<Metadata> {
  const [{ slug }, sp] = await Promise.all([params, searchParams]);
  const path = await loadPath(slug);
  const criteria = parseCriteria(sp);
  const node = path?.at(-1);
  if (!node) {
    const tm = await getTranslations("page.c.slug");
    return { title: tm("metaFallbackTitle"), robots: { index: false } };
  }
  const canonical = categoryHref(node) + (criteria.page > 1 ? `?page=${criteria.page}` : "");
  return {
    title: node.name,
    alternates: { canonical },
    robots: hasRefinements(criteria) ? { index: false, follow: true } : undefined,
  };
}

export default async function CategoryPage({ params, searchParams }: Props) {
  const t = await getTranslations("page.c.slug");
  const [{ slug }, sp] = await Promise.all([params, searchParams]);
  const path = await loadPath(slug);
  if (path === null) notFound();
  const criteria = parseCriteria(sp);
  const node = path?.at(-1);
  const children = node?.children ?? [];
  let result: SearchResponse | undefined;
  if (node) {
    try {
      result = await catalogApi.search(toApiQuery(criteria, node.id));
    } catch {
      result = undefined;
    }
  }
  return (
    <section aria-labelledby="category-title" className="space-y-6">
      {path && (
        <JsonLd
          data={breadcrumbJsonLd([{ name: t("allCategories"), path: "/c" }, ...path.map((c) => ({ name: c.name, path: categoryHref(c) }))])}
        />
      )}
      {path && path.length > 1 && (
        <nav aria-label={t("breadcrumb")}>
          <ol className="flex flex-wrap gap-2 text-sm text-ink-muted">
            <li>
              <Link href="/c" className="hover:underline">{t("allCategories")}</Link>
            </li>
            {path.slice(0, -1).map((c) => (
              <li key={c.id}>
                <span aria-hidden="true">/ </span>
                <Link href={categoryHref(c)} className="hover:underline">
                  {c.name}
                </Link>
              </li>
            ))}
          </ol>
        </nav>
      )}
      {/* 类目横幅（VS Mall 改版 #628）：杏色底、类目名与子类目入口 */}
      <div className="flex flex-wrap items-center justify-between gap-5 rounded-[var(--radius-panel)] bg-warm-100 px-6 py-7 md:px-9 md:py-8">
        <h1 id="category-title" className="font-display text-[28px] font-extrabold tracking-[-0.8px] md:text-4xl">
          {node?.name ?? t("category")}
        </h1>
        {children.length > 0 && (
          <nav aria-label={t("subcategories")}>
            <ul className="flex flex-wrap gap-2.5">
              {children.map((c) => (
                <li key={c.id}>
                  <Link href={categoryHref(c)} className="inline-flex min-h-11 items-center rounded-full bg-surface px-[18px] text-sm font-semibold text-ink hover:text-brand-700 hover:underline">
                    {c.name}
                  </Link>
                </li>
              ))}
            </ul>
          </nav>
        )}
      </div>
      {node && result ? (
        <SearchResults
          result={result}
          criteria={criteria}
          basePath={categoryHref(node)}
          list={{ id: `category_${node.id}`, name: node.name ?? "Category", category: node.name }}
          showCategoryFacet={children.length === 0}
          categoryLink={(id) => {
            const child = (node.children ?? []).find((c) => c.id === id);
            return child ? categoryHref(child) : `/c/category-${id}`;
          }}
        />
      ) : (
        <EmptyState title={t("thisCategoryIsTemporarilyUnavailable")} description={t("pleaseTryAgainInA")} />
      )}
    </section>
  );
}
