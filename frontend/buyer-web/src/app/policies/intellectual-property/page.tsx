import { PolicyPage } from "@/components/legal/policy-page";
import { StaticIntellectualProperty } from "@/components/legal/static/intellectual-property";
import { legalMetadata, requireLegalPages } from "@/lib/legal";

/** 开关在运行时判定：动态渲染（运行时设置缓存 60 秒），避免构建期无后端把 404 固化（设计变更 iteration-4 #87）。 */
export const dynamic = "force-dynamic";
export const metadata = legalMetadata(
  "Intellectual Property Policy",
  "How to report copyright or trademark infringement, and how to send a counter-notice.",
);

/** 正文来自 CMS 当前生效版本，取不到时回退静态内容（变更 iteration-5 #520）。 */
export default async function IntellectualPropertyPage() {
  const legal = await requireLegalPages();
  return PolicyPage({ slug: "intellectual-property", legal, fallback: <StaticIntellectualProperty legal={legal} /> });
}
