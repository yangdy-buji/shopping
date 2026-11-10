import type { Metadata } from "next";
import { RequireBuyer } from "@/components/account/require-buyer";
import { OrdersView } from "@/components/trade/orders-view";
import { getTranslations } from "next-intl/server";

export async function generateMetadata(): Promise<Metadata> {
  const t = await getTranslations("page.orders");
  return { title: t("metaTitle"), robots: { index: false } };
}
export const dynamic = "force-dynamic";

export default function OrdersPage() {
  return (
    <RequireBuyer next="/orders">
      <OrdersView />
    </RequireBuyer>
  );
}
