import type { Metadata } from "next";
import { RequireBuyer } from "@/components/account/require-buyer";
import { OrderDetailView } from "@/components/trade/orders-view";
import { getTranslations } from "next-intl/server";

export async function generateMetadata(): Promise<Metadata> {
  const t = await getTranslations("page.orders.orderNo");
  return { title: t("metaTitle"), robots: { index: false } };
}
export const dynamic = "force-dynamic";

export default async function OrderDetailPage({ params }: { params: Promise<{ orderNo: string }> }) {
  const { orderNo } = await params;
  return (
    <RequireBuyer next={`/orders/${encodeURIComponent(orderNo)}`}>
      <OrderDetailView orderNo={orderNo} />
    </RequireBuyer>
  );
}
