import type { Metadata } from "next";
import Link from "next/link";
import { EmptyState } from "@/components/ui/states";
import { catalogApi, categoryHref, type CategoryNode } from "@/lib/catalog";

/** 全部类目（前台类目树，买家端页面 #2）：服务端渲染，CDN 60 秒。 */
export const revalidate = 60;

export const metadata: Metadata = { title: "All categories", alternates: { canonical: "/c" } };

export default async function CategoriesPage() {
  let tree: CategoryNode[] | undefined;
  try {
    tree = await catalogApi.categories();
  } catch {
    tree = undefined;
  }
  return (
    <section aria-labelledby="categories-title" className="space-y-6">
      <h1 id="categories-title" className="text-2xl font-semibold">
        All categories
      </h1>
      {!tree ? (
        <EmptyState title="Categories are temporarily unavailable" description="Please try again in a moment." />
      ) : tree.length === 0 ? (
        <EmptyState title="No categories yet" description="Check back soon for our full catalog." />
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
