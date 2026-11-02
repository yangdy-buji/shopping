"use client";

import { ApiError } from "@yuanyuan/api-client";
import { useRouter } from "next/navigation";
import { useState } from "react";
import { Button } from "@/components/ui/button";
import { itemParams, track } from "@/lib/analytics";
import { tradeApi } from "@/lib/trade";

/**
 * 加入购物车与立即购买（买家端 #4）：未登录也可加购（游客购物车）；立即购买需要登录，未登录跳登录页并带回当前商品页。
 * 加购被调整（如超可售量按上限加入）时提示原因。
 */
export function AddToCart({
  offerId,
  returnTo,
  price,
}: {
  offerId: string;
  returnTo: string;
  /** 埋点 add_to_cart 的单价（只用 id、金额、数量）。 */
  price?: { amount?: string; currency?: string };
}) {
  const [busy, setBusy] = useState<"cart" | "buy" | null>(null);
  const [message, setMessage] = useState<string | null>(null);
  const router = useRouter();

  const add = async () => {
    setBusy("cart");
    setMessage(null);
    try {
      const page = await tradeApi.addToCart(offerId, "1");
      track("add_to_cart", itemParams(offerId, price, 1));
      const adjusted = (page.messages ?? []).find((m) => m.code !== "MERGED");
      setMessage(adjusted?.text ?? "Added to your cart.");
    } catch (e) {
      setMessage(e instanceof ApiError ? e.message : "We couldn't add this item. Please try again.");
    } finally {
      setBusy(null);
    }
  };

  const buyNow = async () => {
    setBusy("buy");
    setMessage(null);
    try {
      const page = await tradeApi.buyNow(offerId, "1");
      router.push(`/checkout?sid=${encodeURIComponent(page.sid ?? "")}`);
    } catch (e) {
      if (e instanceof ApiError && e.isUnauthenticated) {
        router.push(`/login?next=${encodeURIComponent(returnTo)}`);
        return;
      }
      setMessage(e instanceof ApiError ? e.message : "Something went wrong. Please try again.");
    } finally {
      setBusy(null);
    }
  };

  return (
    <div className="space-y-2">
      <Button className="w-full" loading={busy === "cart"} disabled={busy !== null} onClick={add}>
        Add to cart
      </Button>
      <Button className="w-full" variant="secondary" loading={busy === "buy"} disabled={busy !== null} onClick={buyNow}>
        Buy now
      </Button>
      {message && (
        <p role="status" className="text-sm">
          {message} <a className="text-brand-600 underline" href="/cart">View cart</a>
        </p>
      )}
    </div>
  );
}
