import { request, newIdempotencyKey, formatMoney, type BuyerComponents } from "@yuanyuan/api-client";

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
  return m?.amount ? formatMoney({ amount: m.amount, currency: m.currency ?? "USD" }) : null;
}

/** 券面（面向美国买家）：“$5 off”“10% off (up to $20)”“Free shipping”“Up to $8 off shipping”。 */
export function couponHeadline(c: Face): string {
  if (c.type === "PERCENT_OFF") {
    const cap = money(c.maxDiscount);
    return `${c.percentOff ?? ""}% off${cap ? ` (up to ${cap})` : ""}`;
  }
  if (c.type === "SHIPPING_OFF") {
    const cap = money(c.faceValue);
    return cap ? `Up to ${cap} off shipping` : "Free shipping";
  }
  return `${money(c.faceValue) ?? ""} off`;
}

/** 门槛：“On orders of $50+” / “No minimum”。 */
export function couponCondition(c: Face): string {
  const t = c.threshold?.amount;
  return t && t !== "0.00" && t !== "0" ? `On orders of ${money(c.threshold)}+` : "No minimum";
}

/** 到期日按业务时区（洛杉矶）展示。 */
export function expiryText(iso?: string): string {
  if (!iso) return "";
  const d = new Date(iso);
  return `Expires ${d.toLocaleDateString("en-US", { month: "short", day: "numeric", year: "numeric", timeZone: "America/Los_Angeles" })}`;
}

/** 后端错误码 → 面向买家的文案（未知码用后端 message）。 */
export function couponErrorText(code: string | undefined, fallback: string): string {
  switch (code) {
    case "PROMO_CLAIM_LIMIT":
      return "You've already claimed this coupon.";
    case "PROMO_TEMPLATE_EXHAUSTED":
      return "This coupon has been fully claimed.";
    case "PROMO_NOT_CLAIMABLE":
      return "This coupon isn't available to you.";
    case "PROMO_CODE_CHALLENGE_REQUIRED":
      return "Too many attempts. Please try again later.";
    case "COMMON_UNAUTHENTICATED":
      return "Please sign in to claim coupons.";
    default:
      return fallback;
  }
}
