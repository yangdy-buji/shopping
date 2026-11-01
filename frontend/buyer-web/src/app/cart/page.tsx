import type { Metadata } from "next";
import { CartView } from "@/components/trade/cart-view";

/** 购物车（买家端 #5）：游客也可访问（游客购物车），不缓存。 */
export const metadata: Metadata = { title: "Cart", robots: { index: false } };
export const dynamic = "force-dynamic";

export default function CartPage() {
  return (
    <div className="space-y-4">
      <h1 className="text-2xl font-semibold">Cart</h1>
      <CartView />
    </div>
  );
}
