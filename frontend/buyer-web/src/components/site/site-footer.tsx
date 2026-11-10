import Link from "next/link";
import { CookieSettingsButton } from "@/components/consent/consent-provider";
import { LEGAL_LINKS } from "@/lib/legal";
import { useTranslations } from "next-intl";

/** 加州隐私选择图标（“Your Privacy Choices” 切换图标的简化版，装饰性，文字链接承载含义）。 */
export function PrivacyChoicesIcon() {
  return (
    <svg aria-hidden="true" focusable="false" width="30" height="14" viewBox="0 0 30 14" className="inline-block align-middle">
      <rect x="0.5" y="0.5" width="29" height="13" rx="6.5" fill="#fff" stroke="#0066ff" />
      <path d="M15 0.5h8a6.5 6.5 0 0 1 0 13h-8z" fill="#0066ff" />
      <path d="M5.5 7.2l2 2 3.6-4.2" fill="none" stroke="#0066ff" strokeWidth="1.6" strokeLinecap="round" strokeLinejoin="round" />
      <path d="M19.3 4.6l4.4 4.8M23.7 4.6l-4.4 4.8" stroke="#fff" strokeWidth="1.6" strokeLinecap="round" />
    </svg>
  );
}

/**
 * 页脚（买家端“页脚”：每页都有）。法律与政策链接、“Your Privacy Choices” 入口只在开关 site.legal-pages 打开后显示（用户决定 #3）；
 * “Cookie settings” 始终显示（撤回同意必须随时可用）。
 */
export function SiteFooter({ legalPages }: { legalPages: boolean }) {
  const tl = useTranslations("lib.legal");
  const t = useTranslations("site.siteFooter");
  return (
    <footer className="mt-12 border-t border-line">
      <div className="mx-auto max-w-6xl space-y-3 px-4 py-6 text-sm">
        <nav aria-label={t("footer")}>
          <ul className="flex flex-wrap gap-x-5 gap-y-2">
            <li>
              {/* 帮助中心始终可见（买家端页脚；变更 iteration-5 #243） */}
              <Link href="/help" className="text-ink underline hover:text-brand-700">{t("helpCenter")}</Link>
            </li>
            {legalPages &&
              LEGAL_LINKS.map((l) => (
                <li key={l.href}>
                  <Link href={l.href} className="text-ink underline hover:text-brand-700">
                    {tl(`links.${l.key}`)}
                  </Link>
                </li>
              ))}
            {legalPages && (
              <li>
                <Link href="/privacy-choices" className="inline-flex items-center gap-1 text-ink underline hover:text-brand-700">
                  {t.rich("yourPrivacyChoices", { privacyChoicesIcon: () => <PrivacyChoicesIcon /> })}</Link>
              </li>
            )}
            <li>
              {/* 召回公告始终可见（安全信息，不受法律页面开关影响；变更 iteration-5 #72） */}
              <Link href="/recalls" className="text-ink underline hover:text-brand-700">{t("productRecalls")}</Link>
            </li>
            <li>
              <CookieSettingsButton />
            </li>
          </ul>
        </nav>
        <p className="text-ink-muted">{t("yuanyuan", { getUTCFullYear: String(new Date().getUTCFullYear()) })}</p>
      </div>
    </footer>
  );
}
