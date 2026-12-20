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

export default async function PaymentResultPage({ searchParams }: { searchParams: Promise<{ parent?: string; action?: string }> }) {
  const t = await getTranslations("page.checkout.result");
  const { parent, action } = await searchParams;
  if (!parent) {
    return <EmptyState title={t("orderNotFound")} action={{ label: t("yourOrders"), href: "/orders" }} />;
  }
  return (
    <RequireBuyer next={`/checkout/result?parent=${encodeURIComponent(parent)}`}>
      {/* action=failed：银行验证（3DS）这一步没通过，结果页立即提示（review 2026-12-19 U-02） */}
      <PaymentResultView parent={parent} actionFailed={action === "failed"} />
    </RequireBuyer>
  );
}
