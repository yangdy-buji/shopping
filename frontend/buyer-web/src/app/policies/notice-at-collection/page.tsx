import { PolicyPage } from "@/components/legal/policy-page";
import { StaticNoticeAtCollection } from "@/components/legal/static/notice-at-collection";
import { legalMetadata, requireLegalPages } from "@/lib/legal";

/** 开关在运行时判定：动态渲染（运行时设置缓存 60 秒），避免构建期无后端把 404 固化（设计变更 iteration-4 #87）。 */
export const dynamic = "force-dynamic";
export const metadata = legalMetadata(
  "Notice at Collection",
  "The categories of personal information we collect, why we collect them, who we disclose them to and how long we keep them.",
);

/** 正文来自 CMS 当前生效版本，取不到时回退静态内容（变更 iteration-5 #520）。 */
export default async function NoticeAtCollectionPage() {
  const legal = await requireLegalPages();
  return PolicyPage({ slug: "notice-at-collection", legal, fallback: <StaticNoticeAtCollection legal={legal} /> });
}
