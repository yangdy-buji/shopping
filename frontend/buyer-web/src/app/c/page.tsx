import type { Metadata } from "next";
import Link from "next/link";
import { EmptyState } from "@/components/ui/states";
import { catalogApi, categoryHref, type CategoryNode } from "@/lib/catalog";
import { getTranslations } from "next-intl/server";

/** 全部类目（前台类目树，买家端页面 #2）：服务端渲染，CDN 60 秒。 */
export const revalidate = 60;

export async function generateMetadata(): Promise<Metadata> {
  const t = await getTranslations("page.c");
  return { title: t("metaTitle"), alternates: { canonical: "/c" } };
}

export default async function CategoriesPage() {
  const t = await getTranslations("page.c");
  let tree: CategoryNode[] | undefined;
  try {
    tree = await catalogApi.categories();
  } catch {
    tree = undefined;
  }
  return (
    <section aria-labelledby="categories-title" className="space-y-6">
      <h1 id="categories-title" className="text-2xl font-semibold">{t("allCategories")}</h1>
      {!tree ? (
        <EmptyState title={t("categoriesAreTemporarilyUnavailable")} description={t("pleaseTryAgainInA")} />
      ) : tree.length === 0 ? (
        <EmptyState title={t("noCategoriesYet")} description={t("checkBackSoonForOur")} />
      ) : (
        <ul className="grid gap-6 md:grid-cols-3">
          {tree.map((root) => (
            <li key={root.id}>
              <h2 className="mb-2 text-lg font-semibold">
                <Link href={categoryHref(root)} className="hover:underline">
                  {root.name}
                </Link>
              </h2>
              {(root.children ?? []).length > 0 && (
                <ul className="space-y-1">
                  {(root.children ?? []).map((c) => (
                    <li key={c.id}>
                      <Link href={categoryHref(c)} className="text-ink-muted hover:underline">
                        {c.name}
                      </Link>
                    </li>
                  ))}
                </ul>
              )}
            </li>
          ))}
        </ul>
      )}
    </section>
  );
}
