"use client";

import { ApiError, errorMessage } from "@yuanyuan/api-client";
import { useRouter } from "next/navigation";
import { formatMoney } from "@yuanyuan/api-client";
import { useEffect, useState } from "react";
import { Button } from "@/components/ui/button";
import { itemParams, track } from "@/lib/analytics";
import { SITE_CURRENCY, notifyCartChanged, tradeApi, type SubtotalEstimate } from "@/lib/trade";
import { AttrSelects, type AttrChoice } from "@/components/trade/line-attr-editor";
import { ServiceOptionsCard } from "@/components/services/services";
import { limitText, maxQuantity, usePurchaseLimit } from "./buy-box-estimates";
import { useTranslations } from "next-intl";
import { TRUST_ICONS, TrustIcon } from "@/components/site/trust-icon";
import { useSiteParams } from "@/components/site/site-params";
import { DEFAULT_LOCALE } from "@/i18n/config";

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
      <AttrSelects choices={attrChoices} values={attrs} onChange={setAttrs} />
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
  const tbe = useTranslations("product.buyBoxEstimates");
  const tg = useTranslations("common");
  const t = useTranslations("product.addToCart");
  const [busy, setBusy] = useState<"cart" | "buy" | null>(null);
  const [message, setMessage] = useState<string | null>(null);
  // 失败的提示不能用成功的确认条（变更 iteration-5 #838）：单独一个状态，用错误样式、不带“去购物车”
  const [failure, setFailure] = useState<string | null>(null);
  const [quantity, setQuantity] = useState(1);
  // 数量框的输入草稿（review 2026-12-19）：输入期间允许为空，失焦或回车才解析并夹到 1 至上限；null 表示没有在编辑、显示已提交的数量
  const [draft, setDraft] = useState<string | null>(null);
  const router = useRouter();
  // 限购：数量上限随“每单上限 / 还可买”变化（iteration-4 A11）
  const limit = usePurchaseLimit(offerId);
  const max = maxQuantity(limit);
  const qty = Math.min(quantity, Math.max(max, 1));
  const limitNote = limitText(limit, tbe);
  /** 提交草稿：空或非数字回到 1，超出夹到上限；返回提交后的数量（加购 / 立即购买在输入框未失焦时也先提交）。 */
  const commitDraft = (): number => {
    if (draft === null) return qty;
    const n = Number.parseInt(draft, 10);
    const next = Number.isFinite(n) ? Math.min(Math.max(n, 1), Math.max(max, 1)) : 1;
    setQuantity(next);
    setDraft(null);
    return next;
  };
  const step = (next: number) => {
    setDraft(null);
    setQuantity(next);
  };

  const add = async () => {
    const qty = commitDraft();
    setBusy("cart");
    setMessage(null);
    setFailure(null);
    try {
      const page =
        serviceOfferIds.length > 0 || Object.keys(extAttrs).length > 0
          ? await tradeApi.addToCart(offerId, String(qty), undefined, serviceOfferIds, extAttrs)
          : await tradeApi.addToCart(offerId, String(qty));
      track("add_to_cart", itemParams(offerId, price, qty));
      notifyCartChanged();
      const adjusted = (page.messages ?? []).find((m) => m.code !== "MERGED");
      setMessage(adjusted?.text ?? t("addedToCart"));
    } catch (e) {
      setFailure(errorMessage(e, t("addFailed")));
    } finally {
      setBusy(null);
    }
  };

  const buyNow = async () => {
    const qty = commitDraft();
    setBusy("buy");
    setMessage(null);
    setFailure(null);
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
      setFailure(errorMessage(e, tg("genericError")));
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
      {reached && <p className="text-sm">{t("youveReachedThePurchaseLimit")}</p>}
      {blocked && <p className="text-sm">{t("chooseTheRequiredOptionsFirst")}</p>}
      {/* 下单价格（变更 iteration-5 #691）：紧挨加购 / 立即购买，随数量变化；隐藏价格（MAP）的商品不传 price、不显示 */}
      {price?.amount && !reached && <PurchaseSubtotal offerId={offerId} quantity={qty} withServices={serviceOfferIds.length > 0} />}
      <div className="flex items-stretch gap-3">
        {/* 数量步进（VS Mall 改版 #629）：上限随限购变化（每单上限 / 还可买，默认 10） */}
        {!reached && max > 1 && (
          <div className="flex h-14 flex-none items-center rounded-full border border-line bg-surface" role="group" aria-label={t("quantity")}>
            <button
              type="button"
              aria-label={t("decreaseQuantity")}
              disabled={qty <= 1}
              onClick={() => step(Math.max(1, qty - 1))}
              className="h-full w-12 rounded-l-full text-xl text-ink hover:bg-brand-50 disabled:text-ink-muted disabled:opacity-60"
            >
              <span aria-hidden="true">−</span>
            </button>
            <label htmlFor={`qty-${offerId}`} className="sr-only">{t("quantity")}</label>
            <input
              id={`qty-${offerId}`}
              inputMode="numeric"
              value={draft ?? String(qty)}
              onChange={(e) => setDraft(e.target.value.replace(/\D/g, ""))}
              onBlur={commitDraft}
              onKeyDown={(e) => {
                if (e.key === "Enter") commitDraft();
              }}
              className="w-9 bg-transparent text-center text-base font-semibold text-ink"
            />
            <button
              type="button"
              aria-label={t("increaseQuantity")}
              disabled={qty >= max}
              onClick={() => step(Math.min(max, qty + 1))}
              className="h-full w-12 rounded-r-full text-xl text-ink hover:bg-brand-50 disabled:text-ink-muted disabled:opacity-60"
            >
              <span aria-hidden="true">+</span>
            </button>
          </div>
        )}
        <Button className="h-14 flex-1 text-[17px]" loading={busy === "cart"} disabled={busy !== null || reached || blocked} onClick={add}>{t("addToCart")}</Button>
      </div>
      <Button className="h-14 w-full text-[17px]" variant="accent" loading={busy === "buy"} disabled={busy !== null || reached || blocked} onClick={buyNow}>{t("buyNow")}</Button>
      {failure && (
        <p role="alert" className="rounded-[var(--radius-control)] border border-danger-600 bg-surface px-4 py-3 text-[15px] font-semibold text-danger-600" data-testid="add-to-cart-failed">
          {failure}
        </p>
      )}
      {message && (
        // 加购成功提示做成醒目的确认条，并给出去购物车的按钮（走查 2026-12-06：原来只是一行小字，容易漏看）
        <p role="status" className="flex flex-wrap items-center justify-between gap-x-4 gap-y-2 rounded-[var(--radius-control)] bg-brand-50 px-4 py-3 text-[15px] font-semibold text-brand-700" data-testid="added-to-cart">
          <span className="flex items-center gap-2">
            <TrustIcon d={TRUST_ICONS.check} size={20} />
            {message}
          </span>
          <a className="inline-flex min-h-9 items-center rounded-full bg-brand-600 px-4 text-sm font-bold text-white hover:bg-brand-700 hover:no-underline" href="/cart">{t("viewCart")}</a>
        </p>
      )}
    </div>
  );
}

/** 小计块与首次加载占位共用的外框：最小高度按“小计一行 + 说明一行”留出。 */
const SUBTOTAL_BOX = "min-h-[4.25rem] space-y-0.5 border-t border-line pt-3";

/**
 * 购买区小计（变更 iteration-5 #691）：“Subtotal (N items) $X”，有满减或券时另给优惠后预估；数量变化重新取。
 * 金额由后端 CART 计价给出（与购物车同一口径），前端不做金额运算；运费与税在结算页计算；取不到时不显示。
 * 数量变化、新结果到达前保留上一份结果（半透明、aria-busy），首次加载先占位，避免小计块消失再出现带来的布局跳动（review 2026-12-19）。
 */
export function PurchaseSubtotal({ offerId, quantity, withServices }: { offerId: string; quantity: number; withServices: boolean }) {
  const t = useTranslations("product.addToCart");
  const { taxInclusive } = useSiteParams();
  // 最近一次取数的结果连同它对应的请求（offerId、数量）一起存：据此判断是否还在等新结果
  const [result, setResult] = useState<{ offerId: string; quantity: number; estimate: SubtotalEstimate | null } | null>(null);
  useEffect(() => {
    let alive = true;
    tradeApi.subtotalEstimate(offerId, quantity).then(
      (e) => alive && setResult({ offerId, quantity, estimate: e ?? null }),
      () => alive && setResult({ offerId, quantity, estimate: null }),
    );
    return () => {
      alive = false;
    };
  }, [offerId, quantity]);
  const loading = !result || result.offerId !== offerId || result.quantity !== quantity;
  // 换了商品的旧结果不能沿用；同一商品换数量时沿用上一份
  const estimate = result?.offerId === offerId ? result.estimate : null;
  const item = estimate?.itemAmount as { amount?: string; currency?: string } | undefined;
  const after = estimate?.estimatedSubtotal as { amount?: string; currency?: string } | undefined;
  // 后端回的数量要与当时请求的一致，否则不显示（与金额对不上）
  const shown = item?.amount && result && estimate?.quantity === result.quantity ? result.quantity : null;
  if (!item || shown === null) {
    // 首次加载：留出与小计块相同的最小高度；取不到时不显示
    return loading ? <div className={`${SUBTOTAL_BOX} animate-pulse`} aria-busy="true" data-testid="purchase-subtotal-loading" /> : null;
  }
  // 按站点语言格式化（zh-CN 显示 ¥，不是 en-US 的 CN¥；C5-2b）
  const fmt = (m: { amount?: string; currency?: string }) => formatMoney({ amount: m.amount ?? "0", currency: m.currency ?? SITE_CURRENCY }, DEFAULT_LOCALE);
  const discounted = after?.amount && after.amount !== item.amount;
  return (
    <div className={`${SUBTOTAL_BOX} transition-opacity ${loading ? "opacity-60" : ""}`} aria-busy={loading} data-testid="purchase-subtotal">
      <p className="flex items-baseline justify-between gap-3">
        {/* 件数与金额取自同一份结果：等待新结果时两者仍然对得上 */}
        <span className="text-[15px] text-ink">{t("subtotal", { count: shown })}</span>
        <span className="text-xl font-bold text-ink">{fmt(item)}</span>
      </p>
      {discounted && <p className="text-right text-sm font-semibold text-success-700">{t("afterDiscounts", { amount: fmt(after) })}</p>}
      <p className="text-xs text-ink-muted">{taxInclusive ? t("subtotalNoteTaxIncluded") : t("subtotalNote")}</p>
      {withServices && <p className="text-xs text-ink-muted">{t("servicesNotIncluded")}</p>}
    </div>
  );
}
