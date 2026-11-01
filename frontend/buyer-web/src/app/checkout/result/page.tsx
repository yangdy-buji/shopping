import type { Metadata } from "next";
import { RequireBuyer } from "@/components/account/require-buyer";
import { PaymentResultView } from "@/components/trade/payment-result-view";
import { EmptyState } from "@/components/ui/states";

/** 支付结果（买家端 #9）：提交后或 3DS 回跳后按父单轮询。 */
export const metadata: Metadata = { title: "Order status", robots: { index: false } };
export const dynamic = "force-dynamic";

export default async function PaymentResultPage({ searchParams }: { searchParams: Promise<{ parent?: string }> }) {
  const { parent } = await searchParams;
  if (!parent) {
    return <EmptyState title="Order not found" action={{ label: "Your orders", href: "/orders" }} />;
  }
  return (
    <RequireBuyer next={`/checkout/result?parent=${encodeURIComponent(parent)}`}>
      <PaymentResultView parent={parent} />
    </RequireBuyer>
  );
}
