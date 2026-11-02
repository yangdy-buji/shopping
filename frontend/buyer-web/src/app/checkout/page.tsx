import type { Metadata } from "next";
import { RequireBuyer } from "@/components/account/require-buyer";
import { CheckoutView } from "@/components/trade/checkout-view";
import { EmptyState } from "@/components/ui/states";

/**
 * 结算页（买家端 #7）：sid 在地址栏（刷新恢复本次结算）。支付相关路由使用严格 CSP（nonce），只加载 Stripe 脚本，
 * 不加载任何分析或第三方脚本，见 src/proxy.ts 与 docs/security/payment-page-scripts.md（买家端前端架构 §5）。不支持游客下单。
 */
export const metadata: Metadata = { title: "Checkout", robots: { index: false } };
export const dynamic = "force-dynamic";

export default async function CheckoutPage({ searchParams }: { searchParams: Promise<{ sid?: string }> }) {
  const { sid } = await searchParams;
  if (!sid) {
    // 页面级标题（WCAG 1.3.1 / 2.4.6；axe page-has-heading-one）
    return (
      <div className="space-y-4">
        <h1 className="text-2xl font-semibold">Checkout</h1>
        <EmptyState title="Your checkout session has ended" action={{ label: "Back to cart", href: "/cart" }} />
      </div>
    );
  }
  return (
    <div className="space-y-4">
      <h1 className="text-2xl font-semibold">Checkout</h1>
      <RequireBuyer next={`/checkout?sid=${encodeURIComponent(sid)}`}>
        <CheckoutView sid={sid} />
      </RequireBuyer>
    </div>
  );
}
