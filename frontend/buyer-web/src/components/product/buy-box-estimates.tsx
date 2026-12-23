"use client";

import { ApiError, errorMessage } from "@yuanyuan/api-client";
import { useEffect, useState } from "react";
import { Button } from "@/components/ui/button";
import { money } from "@/lib/product";
import { tradeApi, type DeliveryEstimate, type MoneyData, type PriceEstimate, type PurchaseLimit } from "@/lib/trade";
import { useLocale, useTranslations } from "next-intl";
import type { Translator } from "@/i18n/types";
import { useSiteCountry } from "@/components/site/site-params";
import { range } from "@/lib/delivery-range";
import { rememberDeliveryZip, ZIP_KEY } from "@/lib/delivery-zip";
import { ShippingEstimateBox } from "@/components/trade/shipping-estimate";
import type { StoreFreeShipping } from "@/lib/site";

/**
 * 详情页预估到手价（价格与金额一致性 §6.2，买家端 #4；iteration-4 #332）：与结算同一计价引擎的 DISPLAY 结果。
 * 有优惠时展示“到手价 $X”（只有满减或已领券）或“领券后约 $X”（需先领券），并注明以结算页为准；没有优惠不展示（价格区已显示单价）。
 */
export function EstimatedPrice({ offerId }: { offerId: string }) {
  const tr = useTranslations("product.buyBoxEstimates");
  const [estimate, setEstimate] = useState<PriceEstimate | null>(null);
  useEffect(() => {
    let alive = true;
    tradeApi.priceEstimate(offerId).then(
      (e) => alive && setEstimate(e ?? null),
      () => alive && setEstimate(null),
    );
    return () => {
      alive = false;
    };
  }, [offerId]);
  if (!estimate?.hasDiscount || !estimate.estimatedFinalPrice) return null;
  return (
    <p className="text-sm" data-testid="estimated-price">
      <span className="font-semibold text-success-700">
        {estimate.couponClaimRequired ? tr("withCouponAbout") : tr("yourPrice")}
        {money(estimate.estimatedFinalPrice)}
      </span>{" "}
      <span className="text-xs text-ink-muted">{tr("finalPriceShownAtCheckout")}</span>
    </p>
  );
}

/** 每人限购（专题“防恶意占库存与限购”，iteration-4 #334 同批 A11）：登录买家另给还可买数量。 */
export function usePurchaseLimit(offerId: string | undefined): PurchaseLimit | null {
  const [limit, setLimit] = useState<PurchaseLimit | null>(null);
  useEffect(() => {
    if (!offerId) return;
    let alive = true;
    tradeApi.purchaseLimits([offerId]).then(
      (list) => alive && setLimit((Array.isArray(list) ? list : []).find((l) => l.offerId === offerId) ?? null),
      (e) => {
        if (alive) setLimit(null);
        // 限购取不到时退回默认上限，下单仍由后端拦截；但 404 是路径或接口写错（变更 iteration-5 #346 的教训），要留下痕迹
        if (e instanceof ApiError && e.status === 404) console.error("purchase-limits endpoint not found", e);
      },
    );
    return () => {
      alive = false;
    };
  }, [offerId]);
  return limit;
}

/** 限购下的数量上限：单笔上限与还可买取小，再与默认上限 10 取小；remaining 为 0 时返回 0。 */
export function maxQuantity(limit: PurchaseLimit | null, cap = 10): number {
  const parts = [cap];
  for (const v of [limit?.perOrderMax, limit?.remaining]) {
    if (v !== undefined && v !== null && v !== "") parts.push(Math.floor(Number(v)));
  }
  return Math.max(0, Math.min(...parts));
}

/** 限购文案：“Limit N per customer”（每人）优先，其次“Limit N per order”。 */
export function limitText(limit: PurchaseLimit | null, t: Translator<"product.buyBoxEstimates">): string | null {
  if (!limit) return null;
  if (limit.perBuyerMax) {
    const max = String(Number(limit.perBuyerMax));
    return limit.remaining !== undefined && limit.remaining !== null
      ? t("limitPerCustomerLeft", { max, left: String(Number(limit.remaining)) })
      : t("limitPerCustomer", { max });
  }
  if (limit.perOrderMax) return t("limitPerOrder", { max: String(Number(limit.perOrderMax)) });
  return null;
}


/**
 * 按邮编预计送达（买家端 #4，“首次购买”旅程第 2 步；iteration-4 #334）：选仓预演 + 承运商时效，不锁库存；
 * 不可配送时直接给原因。邮编只存在本浏览器（localStorage，失败忽略）。
 */
/** 中国站不按邮编预估（中国地址无邮编依赖，C5-2b），按收货省份显示一件的运费与预计送达（cn-#99）。 */
export function DeliveryEstimateBox({
  offerId,
  quantity = 1,
  price,
  freeShipping,
}: {
  offerId: string;
  quantity?: number;
  /** 单价与全店包邮门槛：中国站判断这一件是否包邮。 */
  price?: MoneyData;
  freeShipping?: StoreFreeShipping | null;
}) {
  if (useSiteCountry() !== "CN") return <ZipDeliveryEstimate offerId={offerId} quantity={quantity} />;
  return <ShippingEstimateBox items={[{ offerId, quantity: String(quantity) }]} subtotal={price} freeShipping={freeShipping} />;
}

function ZipDeliveryEstimate({ offerId, quantity = 1 }: { offerId: string; quantity?: number }) {
  const tr = useTranslations("product.buyBoxEstimates");
  const [zip, setZip] = useState("");
  const [result, setResult] = useState<DeliveryEstimate | null>(null);
  const [message, setMessage] = useState<string | null>(null);
  const [busy, setBusy] = useState(false);

  const check = async (z: string) => {
    if (!/^\d{5}$/.test(z)) {
      // 格式错误时清掉上一次的送达结果，只留错误提示（staging 走查 B3-1）
      setResult(null);
      setMessage(tr("enterZip"));
      return;
    }
    setBusy(true);
    setMessage(null);
    try {
      setResult(await tradeApi.deliveryEstimate(offerId, z, quantity));
      rememberDeliveryZip(z); // 同步顶栏 “Deliver to”
    } catch (e) {
      setResult(null);
      setMessage(errorMessage(e, tr("checkFailed")));
    } finally {
      setBusy(false);
    }
  };

  useEffect(() => {
    let saved: string | null = null;
    try {
      saved = window.localStorage.getItem(ZIP_KEY);
    } catch {
      saved = null;
    }
    if (!saved || !/^\d{5}$/.test(saved)) return;
    const z = saved;
    // 异步回填（不在 effect 内同步 setState），只在打开页面或换商品时按已保存的邮编查一次
    const t = setTimeout(() => {
      setZip(z);
      void check(z);
    }, 0);
    return () => clearTimeout(t);
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [offerId]);

  return (
    <div className="space-y-2 text-sm" data-testid="delivery-estimate">
      <form
        className="flex items-end gap-2"
        onSubmit={(e) => {
          e.preventDefault();
          void check(zip.trim());
        }}
      >
        <label className="flex flex-col gap-1">
          <span className="text-ink-muted">{tr("deliverToZIP")}</span>
          <input
            className="w-28 vs-field"
            inputMode="numeric"
            maxLength={5}
            value={zip}
            onChange={(e) => setZip(e.target.value.replace(/\D/g, ""))}
            aria-label={tr("zIPCode")}
          />
        </label>
        <Button type="submit" variant="secondary" loading={busy} disabled={busy}>{tr("check")}</Button>
      </form>
      {message && <p role="alert" className="text-danger-600">{message}</p>}
      {result && <DeliveryLine result={result} />}
    </div>
  );
}

export function DeliveryLine({ result }: { result: DeliveryEstimate }) {
  const tr = useTranslations("product.buyBoxEstimates");
  const locale = useLocale();
  if (result.shippable === false) return null;
  if (!result.deliverable) {
    return (
      <p role="status" className="text-danger-600">
        {result.reason ?? tr("thisItemCantBeDelivered")}
      </p>
    );
  }
  if (!result.earliest || !result.latest) return null;
  return (
    <p role="status">{tr.rich("arrives", { strong: () => <strong>{range(result.earliest!, result.latest!, locale)}</strong> })}
      {result.beforeCutoff ? tr("ifYouOrderToday") : ""}
    </p>
  );
}
