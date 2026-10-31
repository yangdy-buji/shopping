import type { Metadata } from "next";

/**
 * 结算页占位（迭代 2 实现）。支付相关路由使用严格 CSP（nonce），不加载任何分析或第三方脚本，
 * 见 src/proxy.ts 与 docs/security/payment-page-scripts.md（买家端前端架构 §5）。
 */
export const metadata: Metadata = { title: "Checkout", robots: { index: false } };
export const dynamic = "force-dynamic";

export default function CheckoutPage() {
  return <h1 className="text-2xl font-semibold">Checkout</h1>;
}
