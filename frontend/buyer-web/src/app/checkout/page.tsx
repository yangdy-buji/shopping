import type { Metadata } from "next";
import { RequireBuyer } from "@/components/account/require-buyer";
import { CheckoutView } from "@/components/trade/checkout-view";
import { EmptyState } from "@/components/ui/states";
import { getTranslations } from "next-intl/server";

/**
 * 结算页（买家端 #7）：sid 在地址栏（刷新恢复本次结算）。支付相关路由使用严格 CSP（nonce），只加载 Stripe 脚本，
 * 不加载任何分析或第三方脚本，见 src/proxy.ts 与 docs/security/payment-page-scripts.md（买家端前端架构 §5）。不支持游客下单。
 */
export async function generateMetadata(): Promise<Metadata> {
  const t = await getTranslations("page.checkout");
  return { title: t("metaTitle"), robots: { index: false } };
}
export const dynamic = "force-dynamic";

export default async function CheckoutPage({ searchParams }: { searchParams: Promise<{ sid?: string }> }) {
  const t = await getTranslations("page.checkout");
  const { sid } = await searchParams;
  if (!sid) {
    // 页面级标题（WCAG 1.3.1 / 2.4.6；axe page-has-heading-one）
    return (
      <div className="space-y-4">
        <h1 className="text-2xl font-semibold">{t("checkout")}</h1>
        <EmptyState title={t("yourCheckoutSessionHasEnded")} action={{ label: t("backToCart"), href: "/cart" }} />
      </div>
    );
  }
  return (
    <div className="space-y-4">
      <h1 className="text-2xl font-semibold">{t("checkout")}</h1>
      <RequireBuyer next={`/checkout?sid=${encodeURIComponent(sid)}`}>
        <CheckoutView sid={sid} />
      </RequireBuyer>
    </div>
  );
}
