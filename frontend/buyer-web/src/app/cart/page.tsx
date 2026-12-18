import type { Metadata } from "next";
import { CartView } from "@/components/trade/cart-view";
import { getStoreFreeShipping } from "@/lib/site";
import { getTranslations } from "next-intl/server";

/** 购物车（买家端 #5）：游客也可访问（游客购物车），不缓存。 */
export async function generateMetadata(): Promise<Metadata> {
  const t = await getTranslations("page.cart");
  return { title: t("metaTitle"), robots: { index: false } };
}
export const dynamic = "force-dynamic";

export default async function CartPage() {
  const [t, freeShipping] = await Promise.all([getTranslations("page.cart"), getStoreFreeShipping()]);
  return (
    <div className="space-y-4">
      <h1 className="text-2xl font-semibold">{t("cart")}</h1>
      <CartView freeShipping={freeShipping} />
    </div>
  );
}
