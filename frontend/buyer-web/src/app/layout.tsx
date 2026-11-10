import type { Metadata } from "next";
import Link from "next/link";
import { AccountNav } from "@/components/account/account-nav";
import { SearchBox } from "@/components/catalog/search-box";
import { AnalyticsLoader } from "@/components/consent/analytics-loader";
import { ChallengeProvider } from "@/components/challenge/challenge";
import { ConsentProvider } from "@/components/consent/consent-provider";
import { DeliveryZip } from "@/components/site/delivery-zip";
import { MobileTabBar } from "@/components/site/mobile-tab-bar";
import { SiteFooter } from "@/components/site/site-footer";
import { SkipLink } from "@/components/ui/skip-link";
import { getSiteSettings } from "@/lib/site";
import "./globals.css";

export const metadata: Metadata = {
  // canonical 等相对地址的基准（买家站主域；本地为网关地址）
  metadataBase: new URL(process.env.SITE_URL ?? "http://localhost:8000"),
  title: { default: "Yuanyuan", template: "%s | Yuanyuan" },
  description: "Shop quality products with fast shipping and easy returns.",
};

/**
 * 根布局：同意层（ConsentProvider）包住全站；GA4 只在同意分析、配置了衡量 ID、且不在结算 / 支付路由时加载（AnalyticsLoader）；
 * 页脚的法律链接与 “Your Privacy Choices” 受开关 site.legal-pages 控制（运行时设置，缓存 60 秒）。
 */
export default async function RootLayout({ children }: { children: React.ReactNode }) {
  const settings = await getSiteSettings();
  return (
    <html lang="en">
      <body className="flex min-h-screen flex-col antialiased">
        <ConsentProvider legalPages={settings.legalPages} config={settings.consent}>
          <ChallengeProvider siteKey={settings.challengeSiteKey}>
          <SkipLink />
          <header className="border-b border-line">
            <div className="mx-auto flex max-w-6xl flex-wrap items-center justify-between gap-3 px-4 py-3">
              <Link href="/" className="text-lg font-semibold text-ink">
                Yuanyuan
              </Link>
              <Link href="/c" className="text-ink hover:underline">
                Categories
              </Link>
              <DeliveryZip />
              <SearchBox />
              <nav aria-label="Account">
                <AccountNav />
              </nav>
            </div>
          </header>
          {/* 主体至少一屏高：页脚始终在首屏之下，客户端渲染的内容长高或跳转时不会把可见的页脚推来推去（CLS） */}
          <main id="main" className="mx-auto min-h-screen w-full max-w-6xl flex-1 px-4 py-8">
            {children}
          </main>
          <SiteFooter legalPages={settings.legalPages} />
          {/* 手机底部标签栏占位：页脚最后一行不被遮住 */}
          <div className="h-12 md:hidden" aria-hidden="true" />
          <MobileTabBar />
          <AnalyticsLoader measurementId={settings.ga4MeasurementId} />
          </ChallengeProvider>
        </ConsentProvider>
      </body>
    </html>
  );
}
