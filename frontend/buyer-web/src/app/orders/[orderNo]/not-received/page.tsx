import type { Metadata } from "next";
import { RequireBuyer } from "@/components/account/require-buyer";
import { NotReceivedView } from "@/components/aftersale/request-views";
import { getTranslations } from "next-intl/server";

export async function generateMetadata(): Promise<Metadata> {
  const t = await getTranslations("page.orders.orderNo.notReceived");
  return { title: t("metaTitle"), robots: { index: false } };
}
export const dynamic = "force-dynamic";

export default async function NotReceivedPage({ params }: { params: Promise<{ orderNo: string }> }) {
  const { orderNo } = await params;
  return (
    <RequireBuyer next={`/orders/${encodeURIComponent(orderNo)}/not-received`}>
      <NotReceivedView orderNo={orderNo} />
    </RequireBuyer>
  );
}
