import type { Metadata } from "next";
import { PolicyPage } from "@/components/legal/policy-page";
import { StaticNoticeAtCollection } from "@/components/legal/static/notice-at-collection";
import { legalMetadata, requireLegalPages, requireUsOnlyLegalPage } from "@/lib/legal";
import { getTranslations } from "next-intl/server";

/** 开关在运行时判定：动态渲染（运行时设置缓存 60 秒），避免构建期无后端把 404 固化（设计变更 iteration-4 #87）。 */
export const dynamic = "force-dynamic";
export async function generateMetadata(): Promise<Metadata> {
  const t = await getTranslations("legal.noticeAtCollection");
  return legalMetadata(t("metaTitle"), t("metaDescription"));
}

/** 正文来自 CMS 当前生效版本，取不到时回退静态内容（变更 iteration-5 #520）。 */
export default async function NoticeAtCollectionPage() {
  // 美国专有页，中国站 404（C5-2b）
  await requireUsOnlyLegalPage();
  const legal = await requireLegalPages();
  return PolicyPage({ slug: "notice-at-collection", legal, fallback: <StaticNoticeAtCollection legal={legal} /> });
}
