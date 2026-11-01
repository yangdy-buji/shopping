import type { Metadata } from "next";
import { RequireBuyer } from "@/components/account/require-buyer";
import { OrderDetailView } from "@/components/trade/orders-view";

export const metadata: Metadata = { title: "Order details", robots: { index: false } };
export const dynamic = "force-dynamic";

export default async function OrderDetailPage({ params }: { params: Promise<{ orderNo: string }> }) {
  const { orderNo } = await params;
  return (
    <RequireBuyer next={`/orders/${encodeURIComponent(orderNo)}`}>
      <OrderDetailView orderNo={orderNo} />
    </RequireBuyer>
  );
}
