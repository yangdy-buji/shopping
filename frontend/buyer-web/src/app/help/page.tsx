import type { Metadata } from "next";
import Link from "next/link";
import { groupArticles, helpApi } from "@/lib/help";
import { getTranslations } from "next-intl/server";

/** 帮助中心目录（买家端 #20，变更 iteration-5 #243）。运行时渲染：构建期没有后端；后端请求缓存 60 秒。 */
export async function generateMetadata(): Promise<Metadata> {
  const t = await getTranslations("page.help");
  return {
    title: t("metaTitle"),
    description: t("metaDescription"),
  };
}
export const dynamic = "force-dynamic";

export default async function HelpCenterPage() {
  const t = await getTranslations("page.help");
  const groups = groupArticles(await helpApi.list(), t("generalCategory"));
  return (
    <div className="mx-auto max-w-3xl space-y-8">
      <header className="space-y-1">
        <h1 className="text-2xl font-semibold">{t("helpCenter")}</h1>
        <p className="text-ink-muted">{t.rich("findAnswersOrContactUs", { link: (chunks) => <Link className="text-brand-600 underline" href="/contact">{chunks}</Link> })}</p>
      </header>
      {groups.length === 0 && <p>{t.rich("noArticlesYetPleaseContact", { link: (chunks) => <Link className="text-brand-600 underline" href="/contact">{chunks}</Link> })}</p>}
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
