import { request, type BuyerComponents } from "@yuanyuan/api-client";

export type SavedPaymentMethod = BuyerComponents["schemas"]["SavedPaymentMethod"];

const BASE = "/api/buyer/v1/payment-methods";

/** 已保存的支付方式（一次性购买；只有品牌、尾号与有效期，卡号只在 Stripe）。 */
export const paymentMethodApi = {
  list: () => request<SavedPaymentMethod[]>(BASE),
  setDefault: (id: string) => request<void>(`${BASE}/${encodeURIComponent(id)}/default`, { method: "POST", body: {} }),
  remove: (id: string) => request<void>(`${BASE}/${encodeURIComponent(id)}`, { method: "DELETE" }),
};

const BRANDS: Record<string, string> = {
  visa: "Visa",
  mastercard: "Mastercard",
  amex: "American Express",
  discover: "Discover",
  diners: "Diners Club",
  jcb: "JCB",
  unionpay: "UnionPay",
};

/** “Visa ending in 4242”；钱包形态标出 Apple Pay / Google Pay；PayPal 只写 PayPal（迭代 5 切片 5E，不展示账户邮箱）。 */
export function cardLabel(m: Pick<SavedPaymentMethod, "brand" | "last4" | "method">): string {
  if ((m.method as string | undefined) === "PAYPAL" || (m.brand ?? "").toLowerCase() === "paypal") return "PayPal";
  const brand = BRANDS[(m.brand ?? "").toLowerCase()] ?? (m.brand ? m.brand : "Card");
  const wallet = m.method === "APPLE_PAY" ? " (Apple Pay)" : m.method === "GOOGLE_PAY" ? " (Google Pay)" : "";
  return `${brand} ending in ${m.last4 ?? "••••"}${wallet}`;
}

/** “Expires 12/2031”。 */
export function expiryLabel(m: Pick<SavedPaymentMethod, "expMonth" | "expYear">): string {
  if (!m.expMonth || !m.expYear) return "";
  return `Expires ${String(m.expMonth).padStart(2, "0")}/${m.expYear}`;
}
