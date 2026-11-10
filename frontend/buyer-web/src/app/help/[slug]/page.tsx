import type { Metadata } from "next";
import Link from "next/link";
import { notFound } from "next/navigation";
import { SimpleMarkdown } from "@/components/help/simple-markdown";
import { helpApi } from "@/lib/help";
import { getTranslations } from "next-intl/server";

/** 帮助文章（当前生效版本；变更 iteration-5 #243）。 */
export const dynamic = "force-dynamic";

type Props = { params: Promise<{ slug: string }> };

export async function generateMetadata({ params }: Props): Promise<Metadata> {
  const { slug } = await params;
  const article = await helpApi.get(slug);
  const tm = await getTranslations("page.help.slug");
  return { title: article?.title ?? tm("metaFallbackTitle") };
}

export default async function HelpArticlePage({ params }: Props) {
  const t = await getTranslations("page.help.slug");
  const { slug } = await params;
  const article = await helpApi.get(slug);
  if (!article) notFound();
  return (
    <article className="mx-auto max-w-3xl space-y-4">
      <nav aria-label={t("breadcrumb")} className="text-sm">
        <Link className="text-brand-600 underline" href="/help">{t("helpCenter")}</Link>{" "}
        / {article.category}
      </nav>
      <h1 className="text-2xl font-semibold">{article.title}</h1>
      <SimpleMarkdown source={article.body ?? ""} />
      <p className="border-t pt-4 text-sm text-ink-muted">{t.rich("stillNeedHelpContactUs", { link: (chunks) => <Link className="text-brand-600 underline" href="/contact">{chunks}</Link> })}</p>
    </article>
  );
}
