import type { Metadata } from "next";
import { getTranslations } from "next-intl/server";
import { RequireBuyer } from "@/components/account/require-buyer";
import { PickupScan } from "@/components/trade/pickup-scan";

export async function generateMetadata(): Promise<Metadata> {
  const t = await getTranslations("page.pickup");
  return { title: t("metaTitle"), robots: { index: false } };
}
export const dynamic = "force-dynamic";

/** 自助取件（cn-#144）：包裹标签二维码的落地页，未登录先登录再回来。路径在 PRIVATE_TOKEN_ROUTES：不加载分析脚本。 */
export default async function PickupPage({ params }: { params: Promise<{ token: string }> }) {
  const { token } = await params;
  return (
    <RequireBuyer next={`/pickup/${encodeURIComponent(token)}`}>
      <PickupScan token={token} />
    </RequireBuyer>
  );
}
