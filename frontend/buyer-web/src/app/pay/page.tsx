import type { Metadata } from "next";
import { RequireBuyer } from "@/components/account/require-buyer";
import { RepayView } from "@/components/trade/orders-view";
import { EmptyState } from "@/components/ui/states";
import { getTranslations } from "next-intl/server";

/** 重新支付（待付款订单）：支付路由，严格 CSP 只放行 Stripe（src/proxy.ts）。 */
export async function generateMetadata(): Promise<Metadata> {
  const t = await getTranslations("page.pay");
  return { title: t("metaTitle"), robots: { index: false } };
}
export const dynamic = "force-dynamic";

export default async function PayPage({ searchParams }: { searchParams: Promise<{ parent?: string }> }) {
  const t = await getTranslations("page.pay");
  const { parent } = await searchParams;
  if (!parent) {
    return <EmptyState title={t("orderNotFound")} action={{ label: t("yourOrders"), href: "/orders" }} />;
  }
  return (
    <RequireBuyer next={`/pay?parent=${encodeURIComponent(parent)}`}>
      <RepayView parent={parent} />
    </RequireBuyer>
  );
}
