import type { Metadata } from "next";
import { RequireBuyer } from "@/components/account/require-buyer";
import { ReceiptView } from "@/components/trade/receipt-view";

export const metadata: Metadata = { title: "Receipt", robots: { index: false } };
export const dynamic = "force-dynamic";

export default async function ReceiptPage({ params }: { params: Promise<{ parentOrderNo: string }> }) {
  const { parentOrderNo } = await params;
  return (
    <RequireBuyer next={`/orders/receipt/${encodeURIComponent(parentOrderNo)}`}>
      <ReceiptView parentOrderNo={parentOrderNo} />
    </RequireBuyer>
  );
}
