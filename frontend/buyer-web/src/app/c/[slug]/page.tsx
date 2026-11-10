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
      <h1 id="category-title" className="text-2xl font-semibold">
        {node?.name ?? t("category")}
      </h1>
      {node && result ? (
        <SearchResults
          result={result}
          criteria={criteria}
          basePath={categoryHref(node)}
          list={{ id: `category_${node.id}`, name: node.name ?? "Category", category: node.name }}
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
