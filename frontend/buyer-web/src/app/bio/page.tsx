import type { Metadata } from "next";
import { getTranslations } from "next-intl/server";
import { BioLinks } from "@/components/bio/bio-links";
import { fetchBio } from "@/lib/bio";

/**
 * link-in-bio 页（平台 SPI 计划 G4；引流页「来源归因 → 2. 短链」）：Instagram / TikTok 主页链接指向这里（主站与 go. 站点的 /bio）。
 * 运行时渲染：构建期没有后端（与帮助中心同做法）；后端请求缓存 5 分钟，后端接口另有 s-maxage=300。
 */
export async function generateMetadata(): Promise<Metadata> {
  const t = await getTranslations("page.bio");
  return { title: t("metaTitle"), description: t("metaDescription") };
}
export const dynamic = "force-dynamic";

export default async function BioPage() {
  return <BioLinks page={await fetchBio()} />;
}
