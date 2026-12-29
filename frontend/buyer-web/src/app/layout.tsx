import type { Metadata } from "next";
import { Inter, Plus_Jakarta_Sans } from "next/font/google";
import { PasskeyPrompt } from "@/components/account/passkey-prompt";
import { AnalyticsLoader } from "@/components/consent/analytics-loader";
import { PosthogLoader } from "@/components/consent/posthog-loader";
import { ChallengeProvider } from "@/components/challenge/challenge";
import { ConsentProvider } from "@/components/consent/consent-provider";
import { SiteParamsProvider } from "@/components/site/site-params";
import { MobileTabBar } from "@/components/site/mobile-tab-bar";
import { RehearsalBanner } from "@/components/site/rehearsal-banner";
import { SiteFooter } from "@/components/site/site-footer";
import { HideOnCheckout } from "@/components/site/checkout-chrome";
import { AnnouncementBar, SiteHeader } from "@/components/site/site-header";
import { ImageVariantProvider } from "@/components/ui/sized-image";
import { SkipLink } from "@/components/ui/skip-link";
import { catalogApi, type CategoryNode } from "@/lib/catalog";
import { imageVariantBases } from "@/lib/image-variant";
import { getSiteSettings, hasClaimableCoupons } from "@/lib/site";
import { NextIntlClientProvider } from "next-intl";
import { getLocale, getMessages, getTranslations } from "next-intl/server";
import { pickMessages, type Messages } from "@/i18n/messages";
import { GLOBAL_NAMESPACES } from "@/i18n/scopes";
import "./globals.css";

/**
 * 字体（VS Mall 设计规范 #621）：Plus Jakarta Sans（标题 700/800）+ Inter（正文）。next/font 在构建时下载并自托管到 /_next/static，
 * 运行时不请求 Google Fonts（买家站 CSP 只允许同源字体与样式）。
 */
const inter = Inter({ subsets: ["latin"], display: "swap", variable: "--font-inter" });
const jakarta = Plus_Jakarta_Sans({ subsets: ["latin"], weight: ["700", "800"], display: "swap", variable: "--font-jakarta" });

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

/** 页头类目导航用的前台类目顶层（缓存 60 秒）；取不到时为空。 */
async function topCategories(): Promise<CategoryNode[]> {
  try {
    const tree = await catalogApi.categories();
    return Array.isArray(tree) ? tree : [];
  } catch {
    return [];
  }
}

/**
 * 根布局：同意层（ConsentProvider）包住全站；GA4 只在同意分析、配置了衡量 ID、且不在结算 / 支付路由时加载（AnalyticsLoader）；
 * 页脚的法律链接与 “Your Privacy Choices” 受开关 site.legal-pages 控制（运行时设置，缓存 60 秒）。
 * 公告条的内容来自 CMS“顶部公告”（随站点设置下发；没有生效公告时不显示，变更 iteration-5 #1044）。
 */
export default async function RootLayout({ children }: { children: React.ReactNode }) {
  const [locale, messages, settings, categories, coupons] = await Promise.all([
    getLocale(),
    getMessages(),
    getSiteSettings(),
    topCategories(),
    hasClaimableCoupons(),
  ]);
  return (
    <html lang={locale} className={`${inter.variable} ${jakarta.variable}`}>
      <body className="flex min-h-screen flex-col bg-surface-muted antialiased">
        {/* 页头、页脚、同意层等全站客户端组件的文案；各路由另外需要的由 app/{目录}/layout.tsx 下发（i18n/scopes.ts） */}
        <NextIntlClientProvider locale={locale} messages={pickMessages(messages as Messages, GLOBAL_NAMESPACES)}>
        {/* 站点参数放在最外层：同意横幅（ConsentProvider 内）也按站点链接（C5-2b） */}
        <SiteParamsProvider value={settings.site}>
        <ImageVariantProvider bases={imageVariantBases()}>
        <ConsentProvider legalPages={settings.legalPages} config={settings.consent}>
          <ChallengeProvider siteKey={settings.challengeSiteKey}>
          <SkipLink />
          {/* 生产彩排镜像才渲染（scripts/deploy-prod.sh PROD_REHEARSAL=1）；结算与支付页也显示 */}
          <RehearsalBanner />
          <HideOnCheckout>
            <AnnouncementBar announcement={settings.announcement} />
          </HideOnCheckout>
          <SiteHeader categories={categories} site={settings.site} />
          {/* 主体至少一屏高：页脚始终在首屏之下，客户端渲染的内容长高或跳转时不会把可见的页脚推来推去（CLS） */}
          <main id="main" className="mx-auto min-h-screen w-full max-w-[1280px] flex-1 px-4 py-6 md:px-6 md:py-8">
            {children}
          </main>
          <SiteFooter
            legalPages={settings.legalPages}
            info={settings.footer}
            site={settings.site}
            coupons={coupons}
            entityName={settings.site.country === "CN" && !settings.legal.entityPending ? settings.legal.entityName : undefined}
            contactEmail={settings.site.country === "CN" ? settings.legal.contactEmail || undefined : undefined}
          />
          {/* 手机底部标签栏占位：页脚最后一行不被遮住 */}
          <div className="h-14 bg-brand-700 md:hidden" aria-hidden="true" />
          <MobileTabBar />
          <PasskeyPrompt enabled={settings.passkeyLogin} />
          <AnalyticsLoader measurementId={settings.ga4MeasurementId} />
          {/* PostHog 浏览事件（平台 SPI K2，第三方先同意制；与 GA4 并存） */}
          <PosthogLoader config={settings.posthog} />
          </ChallengeProvider>
        </ConsentProvider>
        </ImageVariantProvider>
        </SiteParamsProvider>
        </NextIntlClientProvider>
      </body>
    </html>
  );
}
