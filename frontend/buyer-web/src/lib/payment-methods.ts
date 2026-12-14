import { request, type BuyerComponents } from "@yuanyuan/api-client";
import type { Translator } from "@/i18n/types";

export type SavedPaymentMethod = BuyerComponents["schemas"]["SavedPaymentMethod"];

const BASE = "/api/buyer/v1/payment-methods";

type T = Translator<"lib.paymentMethods">;

/** 已保存的支付方式（一次性购买；只有品牌、尾号与有效期，卡号只在 Stripe）。 */
export const paymentMethodApi = {
  list: () => request<SavedPaymentMethod[]>(BASE),
  setDefault: (id: string) => request<void>(`${BASE}/${encodeURIComponent(id)}/default`, { method: "POST", body: {} }),
  remove: (id: string) => request<void>(`${BASE}/${encodeURIComponent(id)}`, { method: "DELETE" }),
};

/** 卡组织 / 钱包品牌名（专有名词，不翻译）。 */
const BRANDS: Record<string, string> = {
  visa: "Visa",
  mastercard: "Mastercard",
  amex: "American Express",
  discover: "Discover",
  diners: "Diners Club",
  jcb: "JCB",
  unionpay: "UnionPay",
  paypal: "PayPal",
  applePay: "Apple Pay",
  googlePay: "Google Pay",
};

/** “Visa ending in 4242”；钱包形态标出 Apple Pay / Google Pay；PayPal 只写 PayPal（迭代 5 切片 5E，不展示账户邮箱）。 */
export function cardLabel(m: Pick<SavedPaymentMethod, "brand" | "last4" | "method">, t: T): string {
  if ((m.method as string | undefined) === "PAYPAL" || (m.brand ?? "").toLowerCase() === "paypal") return BRANDS.paypal;
  const brand = BRANDS[(m.brand ?? "").toLowerCase()] ?? (m.brand ? m.brand : t("card"));
  const label = t("endingIn", { brand, last4: m.last4 ?? "••••" });
  return m.method === "APPLE_PAY" ? t("withWallet", { label, wallet: BRANDS.applePay }) : m.method === "GOOGLE_PAY" ? t("withWallet", { label, wallet: BRANDS.googlePay }) : label;
}

/** “Expires 12/2031”。 */
export function expiryLabel(m: Pick<SavedPaymentMethod, "expMonth" | "expYear">, t: T): string {
  if (!m.expMonth || !m.expYear) return "";
  return t("expires", { month: String(m.expMonth).padStart(2, "0"), year: String(m.expYear) });
}

/** 服务端支付摘要里的国内渠道名（common-core PaymentLabels；早期订单存的是 “Wechat Pay”）→ 文案 key。 */
const CHANNEL_BRIEFS: Record<string, "wechatPay" | "alipay"> = {
  "wechat pay": "wechatPay",
  alipay: "alipay",
};

/** 订单详情与收据的支付方式：微信支付、支付宝按页面语言显示（中国站为中文）；卡号摘要等其余原样。 */
export function paymentBriefText(brief: string | null | undefined, t: T): string {
  if (!brief) return "";
  const key = CHANNEL_BRIEFS[brief.trim().toLowerCase()];
  return key ? t(key) : brief;
}
