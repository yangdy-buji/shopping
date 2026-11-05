"use client";

import { ApiError, errorMessage } from "@yuanyuan/api-client";
import { useRouter } from "next/navigation";
import { useState } from "react";
import { Button } from "@/components/ui/button";
import { itemParams, track } from "@/lib/analytics";
import { tradeApi } from "@/lib/trade";
import { GENERIC_ERROR } from "@/lib/copy";
import { ServiceOptionsCard } from "@/components/services/services";
import { limitText, maxQuantity, usePurchaseLimit } from "./buy-box-estimates";

/**
 * 加入购物车与立即购买（买家端 #4）：未登录也可加购（游客购物车）；立即购买需要登录，未登录跳登录页并带回当前商品页。
 * 加购被调整（如超可售量按上限加入）时提示原因。
 */
/** 商品页购买区：服务选项卡片 + 加购 / 立即购买（服务勾选随请求带上）。 */
export function PurchaseWithServices({
  offerId,
  returnTo,
  price,
  attrChoices = [],
}: {
  offerId: string;
  returnTo: string;
  price?: { amount?: string; currency?: string };
  /** 买家可选属性（如礼品装箱单），不收费。 */
  attrChoices?: AttrChoice[];
}) {
  const [services, setServices] = useState<string[]>([]);
  const [attrs, setAttrs] = useState<Record<string, string>>({});
  const missing = attrChoices.some((c) => c.required && !attrs[c.code ?? ""]);
  return (
    <>
      <ServiceOptionsCard offerId={offerId} selected={services} onChange={setServices} />
      {attrChoices.map((c) => (
        <label key={c.code} className="flex items-center gap-2 text-sm">
          <span>{c.label}</span>
          <select
            className="rounded border border-line px-2 py-1"
            aria-label={c.label}
            value={attrs[c.code ?? ""] ?? ""}
            onChange={(e) => {
              const code = c.code ?? "";
              const value = e.target.value;
              setAttrs((prev) => {
                const next = { ...prev };
                if (value) {
                  next[code] = value;
                } else {
                  delete next[code];
                }
                return next;
              });
            }}
          >
            <option value="">{c.required ? "Select" : "No preference"}</option>
            {(c.values ?? []).map((v) => (
              <option key={v.value} value={v.value}>
                {v.label}
              </option>
            ))}
          </select>
        </label>
      ))}
      <AddToCart
        offerId={offerId}
        returnTo={returnTo}
        price={price}
        serviceOfferIds={services}
        extAttrs={attrs}
        blocked={missing}
      />
    </>
  );
}

export type AttrChoice = {
  code?: string;
  label?: string;
  required?: boolean;
  values?: { value?: string; label?: string }[];
};

export function AddToCart({
  offerId,
  returnTo,
  price,
  serviceOfferIds = [],
  extAttrs = {},
  blocked = false,
}: {
  offerId: string;
  returnTo: string;
  /** 已勾选的可选服务（迭代 6 切片 6A）。 */
  serviceOfferIds?: string[];
  /** 买家选择的扩展属性。 */
  extAttrs?: Record<string, string>;
  /** 必选属性还没选：不能加购。 */
  blocked?: boolean;
  /** 埋点 add_to_cart 的单价（只用 id、金额、数量）。 */
  price?: { amount?: string; currency?: string };
}) {
  const [busy, setBusy] = useState<"cart" | "buy" | null>(null);
  const [message, setMessage] = useState<string | null>(null);
  const [quantity, setQuantity] = useState(1);
  const router = useRouter();
  // 限购：数量上限随“每单上限 / 还可买”变化（iteration-4 A11）
  const limit = usePurchaseLimit(offerId);
  const max = maxQuantity(limit);
  const qty = Math.min(quantity, Math.max(max, 1));
  const limitNote = limitText(limit);

  const add = async () => {
    setBusy("cart");
    setMessage(null);
    try {
      const page =
        serviceOfferIds.length > 0 || Object.keys(extAttrs).length > 0
          ? await tradeApi.addToCart(offerId, String(qty), undefined, serviceOfferIds, extAttrs)
          : await tradeApi.addToCart(offerId, String(qty));
      track("add_to_cart", itemParams(offerId, price, qty));
      const adjusted = (page.messages ?? []).find((m) => m.code !== "MERGED");
      setMessage(adjusted?.text ?? "Added to your cart.");
    } catch (e) {
      setMessage(errorMessage(e, "We couldn't add this item. Please try again."));
    } finally {
      setBusy(null);
    }
  };

  const buyNow = async () => {
    setBusy("buy");
    setMessage(null);
    try {
      const page =
        serviceOfferIds.length > 0 || Object.keys(extAttrs).length > 0
          ? await tradeApi.buyNow(offerId, String(qty), serviceOfferIds, extAttrs)
          : await tradeApi.buyNow(offerId, String(qty));
      router.push(`/checkout?sid=${encodeURIComponent(page.sid ?? "")}`);
    } catch (e) {
      if (e instanceof ApiError && e.isUnauthenticated) {
        router.push(`/login?next=${encodeURIComponent(returnTo)}`);
        return;
      }
      setMessage(errorMessage(e, GENERIC_ERROR));
    } finally {
      setBusy(null);
    }
  };

  const reached = limit !== null && max === 0;
  return (
    <div className="space-y-2">
      {limitNote && (
        <p className="text-sm text-warning-700" data-testid="purchase-limit">
          {limitNote}
        </p>
      )}
      {!reached && max > 1 && (
        <label className="flex items-center gap-2 text-sm">
          <span>Qty</span>
          <select
            className="rounded border border-line px-2 py-1"
            value={qty}
            onChange={(e) => setQuantity(Number(e.target.value))}
            aria-label="Quantity"
          >
            {Array.from({ length: max }, (_, i) => i + 1).map((n) => (
              <option key={n} value={n}>
                {n}
              </option>
            ))}
          </select>
        </label>
      )}
      {reached && <p className="text-sm">You&apos;ve reached the purchase limit for this item.</p>}
      {blocked && <p className="text-sm">Choose the required options first.</p>}
      <Button className="w-full" loading={busy === "cart"} disabled={busy !== null || reached || blocked} onClick={add}>
        Add to cart
      </Button>
      <Button className="w-full" variant="secondary" loading={busy === "buy"} disabled={busy !== null || reached || blocked} onClick={buyNow}>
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
