import { loadStripe, type Stripe } from "@stripe/stripe-js";

/**
 * Stripe.js 只在结算与支付路由加载（严格 CSP 只放行 js.stripe.com，见 src/proxy.ts）。可发布密钥来自构建期环境变量
 * NEXT_PUBLIC_STRIPE_PUBLISHABLE_KEY；未配置时页面显示“支付未配置”，不加载脚本、不能提交。
 */
export function publishableKey(): string {
  return process.env.NEXT_PUBLIC_STRIPE_PUBLISHABLE_KEY ?? "";
}

let cached: Promise<Stripe | null> | undefined;

export function stripePromise(): Promise<Stripe | null> | null {
  const key = publishableKey();
  if (!key) return null;
  cached ??= loadStripe(key);
  return cached;
}

/** 金额（"12.34"）→ 最小货币单位（1234），Payment Element 延迟创建 Intent 模式需要整数分。 */
export function toMinorUnits(amount: string): number {
  const [whole, frac = ""] = amount.split(".");
  const cents = (frac + "00").slice(0, 2);
  const sign = whole.startsWith("-") ? -1 : 1;
  return sign * (Math.abs(Number.parseInt(whole, 10)) * 100 + Number.parseInt(cents, 10));
}
