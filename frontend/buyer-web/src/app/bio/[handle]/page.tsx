import type { Metadata } from "next";
import { getTranslations } from "next-intl/server";
import { BioLinks } from "@/components/bio/bio-links";
import { notFound } from "next/navigation";
import { fetchBioByHandle } from "@/lib/bio";

type Props = { params: Promise<{ handle: string }> };

/** 单个账号的 link-in-bio 页（/bio/{账号名}，忽略大小写与 @）；同名的 Instagram 与 TikTok 账号合并展示。 */
export async function generateMetadata({ params }: Props): Promise<Metadata> {
  const { handle } = await params;
  const t = await getTranslations("page.bio");
  return { title: t("metaTitleHandle", { handle: decodeURIComponent(handle).replace(/^@/, "") }), description: t("metaDescription") };
}
export const dynamic = "force-dynamic";

export default async function BioHandlePage({ params }: Props) {
  const { handle } = await params;
  const page = await fetchBioByHandle(decodeURIComponent(handle));
  if (page === "notFound") notFound();
  return <BioLinks page={page} />;
}
