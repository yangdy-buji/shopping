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
import { NextIntlClientProvider } from "next-intl";
import { getLocale, getMessages, getTranslations } from "next-intl/server";
import { pickMessages, type Messages } from "@/i18n/messages";
import { GLOBAL_NAMESPACES } from "@/i18n/scopes";
import "./globals.css";

/** 站点标题与描述走资源（SEO，i18n-plan §6.1）。 */
export async function generateMetadata(): Promise<Metadata> {
  const t = await getTranslations("page.layout");
  return {
    // canonical 等相对地址的基准（买家站主域；本地为网关地址）
    metadataBase: new URL(process.env.SITE_URL ?? "http://localhost:8000"),
    title: { default: t("metaTitle"), template: t("metaTitleTemplate") },
    description: t("metaDescription"),
  };
}

/**
 * 根布局：同意层（ConsentProvider）包住全站；GA4 只在同意分析、配置了衡量 ID、且不在结算 / 支付路由时加载（AnalyticsLoader）；
 * 页脚的法律链接与 “Your Privacy Choices” 受开关 site.legal-pages 控制（运行时设置，缓存 60 秒）。
 */
export default async function RootLayout({ children }: { children: React.ReactNode }) {
  const [t, locale, messages, settings] = await Promise.all([
    getTranslations("page.layout"),
    getLocale(),
    getMessages(),
    getSiteSettings(),
  ]);
  return (
    <html lang={locale}>
      <body className="flex min-h-screen flex-col antialiased">
        {/* 页头、页脚、同意层等全站客户端组件的文案；各路由另外需要的由 app/{目录}/layout.tsx 下发（i18n/scopes.ts） */}
        <NextIntlClientProvider locale={locale} messages={pickMessages(messages as Messages, GLOBAL_NAMESPACES)}>
        <ConsentProvider legalPages={settings.legalPages} config={settings.consent}>
          <ChallengeProvider siteKey={settings.challengeSiteKey}>
          <SkipLink />
          <header className="border-b border-line">
            <div className="mx-auto flex max-w-6xl flex-wrap items-center justify-between gap-3 px-4 py-3">
              <Link href="/" className="text-lg font-semibold text-ink">{t("yuanyuan")}</Link>
              <Link href="/c" className="text-ink hover:underline">{t("categories")}</Link>
              <DeliveryZip />
              <SearchBox />
              <nav aria-label={t("account")}>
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
        </NextIntlClientProvider>
      </body>
    </html>
  );
}
