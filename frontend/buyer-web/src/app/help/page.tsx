import type { Metadata } from "next";
import Link from "next/link";
import { groupArticles, helpApi } from "@/lib/help";

/** 帮助中心目录（买家端 #20，变更 iteration-5 #243）。运行时渲染：构建期没有后端；后端请求缓存 60 秒。 */
export const metadata: Metadata = {
  title: "Help Center",
  description: "Answers about orders, shipping, returns, payments and your account.",
};
export const dynamic = "force-dynamic";

export default async function HelpCenterPage() {
  const groups = groupArticles(await helpApi.list());
  return (
    <div className="mx-auto max-w-3xl space-y-8">
      <header className="space-y-1">
        <h1 className="text-2xl font-semibold">Help Center</h1>
        <p className="text-ink-muted">Find answers, or <Link className="text-brand-600 underline" href="/contact">contact us</Link>.</p>
      </header>
      {groups.length === 0 && <p>No articles yet. Please <Link className="text-brand-600 underline" href="/contact">contact us</Link>.</p>}
      {groups.map((g) => (
        <section key={g.category} className="space-y-2">
          <h2 className="text-lg font-semibold">{g.category}</h2>
          <ul className="space-y-1">
            {g.items.map((a) => (
              <li key={a.slug}>
                <Link className="text-brand-600 underline" href={`/help/${a.slug}`}>
                  {a.title}
                </Link>
              </li>
            ))}
          </ul>
        </section>
      ))}
    </div>
  );
}
