import type { Metadata } from "next";
import { RequireBuyer } from "@/components/account/require-buyer";
import { PaymentResultView } from "@/components/trade/payment-result-view";
import { EmptyState } from "@/components/ui/states";
import { getTranslations } from "next-intl/server";

/** 支付结果（买家端 #9）：提交后或 3DS 回跳后按父单轮询。 */
export async function generateMetadata(): Promise<Metadata> {
  const t = await getTranslations("page.checkout.result");
  return { title: t("metaTitle"), robots: { index: false } };
}
export const dynamic = "force-dynamic";

export default async function PaymentResultPage({ searchParams }: { searchParams: Promise<{ parent?: string }> }) {
  const t = await getTranslations("page.checkout.result");
  const { parent } = await searchParams;
  if (!parent) {
    return <EmptyState title={t("orderNotFound")} action={{ label: t("yourOrders"), href: "/orders" }} />;
  }
  return (
    <RequireBuyer next={`/checkout/result?parent=${encodeURIComponent(parent)}`}>
      <PaymentResultView parent={parent} />
    </RequireBuyer>
  );
}
