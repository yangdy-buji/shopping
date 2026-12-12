import { request, newIdempotencyKey, formatMoney, type BuyerComponents } from "@yuanyuan/api-client";
import { DEFAULT_LOCALE } from "@/i18n/config";
import { codeText, type Translator } from "@/i18n/types";
import { formatDate } from "@/lib/format";
import { SITE_BUSINESS_ZONE } from "@/lib/site";

type T = Translator<"lib.promotion">;

type S = BuyerComponents["schemas"];
export type ClaimableCoupon = S["ClaimableCouponItem"];
export type BuyerCoupon = S["BuyerCouponItem"];
export type CouponPage = S["PageResultBuyerCouponItem"];
export type PromotionTag = S["PromotionTagItem"];
export type CouponTab = "AVAILABLE" | "USED" | "EXPIRED";

const BUYER = "/api/buyer/v1";

/** 买家券接口（浏览器直接调用同域 /api/buyer；领取与兑换带 Idempotency-Key，网络重试不重复领）。 */
export const couponApi = {
  claimable: (offerId?: string) =>
    request<ClaimableCoupon[]>(`${BUYER}/coupons/claimable${offerId ? `?offerId=${encodeURIComponent(offerId)}` : ""}`),
  claim: (templateId: string, requestId: string = newIdempotencyKey()) =>
    request<BuyerCoupon>(`${BUYER}/coupons/claim`, { method: "POST", body: { templateId, requestId } }),
  redeem: (code: string, requestId: string = newIdempotencyKey(), challengeToken?: string) =>
    request<BuyerCoupon>(`${BUYER}/coupons/redeem`, { method: "POST", body: { code, requestId, challengeToken } }),
  mine: (tab: CouponTab, page = 1) => request<CouponPage>(`${BUYER}/coupons?tab=${tab}&page=${page}&size=20`),
  tags: (offerIds: string[]) =>
    request<Record<string, PromotionTag[]>>(`${BUYER}/promotions/tags?offerIds=${offerIds.map(encodeURIComponent).join(",")}`),
};

type Face = {
  type?: string;
  faceValue?: { amount?: string; currency?: string };
  percentOff?: string;
  maxDiscount?: { amount?: string; currency?: string };
  threshold?: { amount?: string; currency?: string };
};

function money(m?: { amount?: string; currency?: string }): string | null {
  return m?.amount ? formatMoney({ amount: m.amount, currency: m.currency ?? "USD" }, DEFAULT_LOCALE) : null;
}

/** 券面（面向美国买家）：“$5 off”“10% off (up to $20)”“Free shipping”“Up to $8 off shipping”。 */
export function couponHeadline(c: Face, t: T): string {
  if (c.type === "PERCENT_OFF") {
    const cap = money(c.maxDiscount);
    const percent = String(c.percentOff ?? "");
    return cap ? t("percentOffCapped", { percent, cap }) : t("percentOff", { percent });
  }
  if (c.type === "SHIPPING_OFF") {
    const cap = money(c.faceValue);
    return cap ? t("shippingOffCapped", { cap }) : t("freeShipping");
  }
  return t("amountOff", { amount: money(c.faceValue) ?? "" });
}

/** 门槛：“On orders of $50+” / “No minimum”。 */
export function couponCondition(c: Face, t: T): string {
  const th = c.threshold?.amount;
  return th && th !== "0.00" && th !== "0" ? t("minimum", { amount: money(c.threshold) ?? "" }) : t("noMinimum");
}

/** 到期日按站点业务日时区展示。 */
export function expiryText(iso: string | undefined, t: T, locale: string = DEFAULT_LOCALE, zone: string = SITE_BUSINESS_ZONE): string {
  if (!iso) return "";
  return t("expires", { date: formatDate(iso, locale, { month: "short", day: "numeric", year: "numeric", timeZone: zone }) });
}

/** 后端错误码 → 面向买家的文案（未知码用后端 message）。 */
export function couponErrorText(code: string | undefined, fallback: string, t: T): string {
  return codeText(t, "error", code, fallback);
}
