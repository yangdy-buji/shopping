import type { Metadata } from "next";
import Link from "next/link";
import { EmptyState } from "@/components/ui/states";
import { catalogApi, categoryHref, type CategoryNode } from "@/lib/catalog";
import { getTranslations } from "next-intl/server";

/**
 * 全部类目（前台类目树，买家端页面 #2）：每次请求服务端渲染，类目树经 fetch 缓存 60 秒。不用 ISR：构建时连不上后端，
 * 预渲染出的“暂时不可用”页会在每次部署 / 重启后先发给第一个访客（验收跟进 #686）。
 */
export const dynamic = "force-dynamic";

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
      <h1 id="categories-title" className="font-display text-[28px] font-extrabold tracking-[-0.8px] md:text-4xl">{t("allCategories")}</h1>
      {!tree ? (
        <EmptyState title={t("categoriesAreTemporarilyUnavailable")} description={t("pleaseTryAgainInA")} />
      ) : tree.length === 0 ? (
        <EmptyState title={t("noCategoriesYet")} description={t("checkBackSoonForOur")} />
      ) : (
        <ul className="grid gap-6 sm:grid-cols-2 lg:grid-cols-3">
          {tree.map((root) => (
            <li key={root.id} className="rounded-[var(--radius-card)] bg-surface p-6">
              <h2 className="mb-3 font-display text-xl font-extrabold">
                <Link href={categoryHref(root)} className="text-ink hover:text-brand-700 hover:underline">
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
