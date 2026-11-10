import { PolicyPage } from "@/components/legal/policy-page";
import { StaticReturns } from "@/components/legal/static/returns";
import { legalMetadata, requireLegalPages } from "@/lib/legal";

/** 开关在运行时判定：动态渲染（运行时设置缓存 60 秒），避免构建期无后端把 404 固化（设计变更 iteration-4 #87）。 */
export const dynamic = "force-dynamic";
export const metadata = legalMetadata("Returns & Refunds", "How to return an item, when you get your refund, and how to cancel an order.");

/** 正文来自 CMS 当前生效版本，取不到时回退静态内容（变更 iteration-5 #520）。 */
export default async function ReturnsPolicyPage() {
  const legal = await requireLegalPages();
  return PolicyPage({ slug: "returns", legal, fallback: <StaticReturns legal={legal} /> });
}
