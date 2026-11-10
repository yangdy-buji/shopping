import type { Metadata } from "next";
import { RequireBuyer } from "@/components/account/require-buyer";
import { ReceiptView } from "@/components/trade/receipt-view";
import { getTranslations } from "next-intl/server";

export async function generateMetadata(): Promise<Metadata> {
  const t = await getTranslations("page.orders.receipt.parentOrderNo");
  return { title: t("metaTitle"), robots: { index: false } };
}
export const dynamic = "force-dynamic";

export default async function ReceiptPage({ params }: { params: Promise<{ parentOrderNo: string }> }) {
  const { parentOrderNo } = await params;
  return (
    <RequireBuyer next={`/orders/receipt/${encodeURIComponent(parentOrderNo)}`}>
      <ReceiptView parentOrderNo={parentOrderNo} />
    </RequireBuyer>
  );
}
