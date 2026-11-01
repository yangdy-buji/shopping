import type { Metadata } from "next";
import { RequireBuyer } from "@/components/account/require-buyer";
import { OrdersView } from "@/components/trade/orders-view";

export const metadata: Metadata = { title: "Your orders", robots: { index: false } };
export const dynamic = "force-dynamic";

export default function OrdersPage() {
  return (
    <RequireBuyer next="/orders">
      <OrdersView />
    </RequireBuyer>
  );
}
