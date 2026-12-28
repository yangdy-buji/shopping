import Link from "next/link";
import { CookieSettingsButton } from "@/components/consent/consent-provider";
import { legalLinksFor } from "@/lib/legal";
import { useTranslations } from "next-intl";
import { DEFAULT_SITE_PARAMS, type SiteFooterInfo, type SiteParams } from "@/lib/site";
import { DEFAULT_WORDMARK, Wordmark } from "./brand-logo";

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

/** 公安备案查询页：编号取备案号里的 14 位数字；取不到时链接到平台首页。 */
export function psbQueryUrl(psbNo: string): string {
  const code = /\d{14}/.exec(psbNo)?.[0];
  return code ? `https://beian.mps.gov.cn/#/query/webSearch?code=${code}` : "https://beian.mps.gov.cn/";
}

/** 页脚分栏：帮助栏放购物相关政策，底栏放隐私与法律条款（各链接只出现一次）。 */
const HELP_KEYS = new Set(["shipping", "returns", "contact"]);

const LINK = "text-on-brand-muted underline-offset-2 hover:text-white hover:underline";

/**
 * 页脚（买家端“页脚”：每页都有；VS Mall 改版 #624：深青绿底、字标与口号、分栏）。法律与政策链接、“Your Privacy Choices” 入口只在开关
 * site.legal-pages 打开后显示（用户决定 #3）；帮助中心、召回公告（安全信息，#72）、“Cookie settings”（撤回同意必须随时可用）始终显示。
 * 中国站（cn-#26）：配置了 ICP 备案号时链接到工信部备案系统，公安备案号链接到公安备案查询页（cn-#137）；没配置的不显示。
 * 客服电话与服务时间不放页脚，只在联系页（/contact）显示，页脚留“联系我们”入口与客服邮箱（用户 2026-12-24，cn-#103）。
 * 营业执照公示（《电子商务法》第 15 条，cn-#62）：配置了统一社会信用代码或执照公示链接才显示；有链接时“营业执照”链接到它。
 */
export function SiteFooter({
  legalPages,
  info = {},
  site = DEFAULT_SITE_PARAMS,
  entityName,
  contactEmail,
  coupons = true,
}: {
  legalPages: boolean;
  info?: SiteFooterInfo;
  site?: SiteParams;
  /** 运营主体全称（中国站已配置时传入）：版权行写主体名，买家在页脚就能看到是谁在经营（cn-#85）；不传写字标。 */
  entityName?: string;
  /** 客服邮箱（中国站已配置时传入）：帮助栏“联系我们”下面显示（cn-#103）；不传不显示。 */
  contactEmail?: string;
  /** 现在有没有可领的券：没有时不显示“领券中心”入口（cn-#86）。 */
  coupons?: boolean;
}) {
  const tl = useTranslations("lib.legal");
  const t = useTranslations("site.siteFooter");
  // 中国站不链接美国专有页（CCPA 收集说明、无障碍声明）与加州“隐私选择”（C5-2b，§5.13）
  const china = site.country === "CN";
  const links = legalLinksFor(site.country);
  const help = legalPages ? links.filter((l) => HELP_KEYS.has(l.key)) : [];
  const legal = legalPages ? links.filter((l) => !HELP_KEYS.has(l.key)) : [];
  const wordmark = site.brandWordmark || DEFAULT_WORDMARK;
  return (
    <footer className="mt-16 bg-brand-700 text-on-brand-muted md:mt-20">
      <nav aria-label={t("footer")} className="mx-auto flex max-w-[1280px] flex-col gap-10 px-4 pb-8 pt-12 md:px-6 md:pt-14">
        <div className="grid gap-8 sm:grid-cols-2 lg:grid-cols-4">
          <div className="flex flex-col gap-3.5">
            <Wordmark onBrand size={26} label={wordmark} text={wordmark} />
            <p className="text-[15px] leading-relaxed">
              {t("sloganLine1")}{" "}
              <br />
              {t("sloganLine2")}
            </p>
          </div>
          <div className="flex flex-col gap-2.5 text-sm">
            <h2 className="text-[15px] font-bold text-white">{t("shop")}</h2>
            <ul className="flex flex-col gap-2.5">
              <li>
                <Link href="/c" className={LINK}>{t("allCategories")}</Link>
              </li>
              <li>
                {/* 召回公告始终可见（安全信息，不受法律页面开关影响；变更 iteration-5 #72） */}
                <Link href="/recalls" className={LINK}>{t("productRecalls")}</Link>
              </li>
            </ul>
          </div>
          <div className="flex flex-col gap-2.5 text-sm">
            <h2 className="text-[15px] font-bold text-white">{t("help")}</h2>
            <ul className="flex flex-col gap-2.5">
              <li>
                {/* 帮助中心始终可见（买家端页脚；变更 iteration-5 #243） */}
                <Link href="/help" className={LINK}>{t("helpCenter")}</Link>
              </li>
              {help.map((l) => (
                <li key={l.href}>
                  <Link href={l.href} className={LINK}>{tl(`links.${l.key}`)}</Link>
                </li>
              ))}
              {contactEmail && (
                <li>
                  <a href={`mailto:${contactEmail}`} className={`${LINK} break-all`} data-testid="footer-email">{t("serviceEmail", { email: contactEmail })}</a>
                </li>
              )}
            </ul>
          </div>
          {/* 第四栏：账户入口（走查 2026-12-06：四栏网格原来只用了三栏，右侧空着） */}
          <div className="flex flex-col gap-2.5 text-sm">
            <h2 className="text-[15px] font-bold text-white">{t("account")}</h2>
            <ul className="flex flex-col gap-2.5">
              <li>
                <Link href="/account" className={LINK}>{t("yourAccount")}</Link>
              </li>
              <li>
                <Link href="/orders" className={LINK}>{t("trackAnOrder")}</Link>
              </li>
              <li>
                <Link href="/account/favorites" className={LINK}>{t("savedItems")}</Link>
              </li>
              {coupons && (
                <li>
                  <Link href="/coupons" className={LINK}>{t("coupons")}</Link>
                </li>
              )}
            </ul>
          </div>
        </div>
        {/* 一行排完：左边版权与备案，右边政策链接；宽度不够时自动换行（用户 2026-12-28） */}
        <div className="flex flex-wrap items-center justify-between gap-x-8 gap-y-3 border-t border-white/25 pt-5 text-[13px]">
          <div className="flex flex-wrap items-center gap-x-[18px] gap-y-2">
            <p data-testid="footer-copyright">{t("copyright", { year: String(new Date().getUTCFullYear()), wordmark: entityName || wordmark })}</p>
            {(info.icpNo || info.psbNo || info.businessLicenseCreditCode) && (
              <div className="flex flex-wrap items-center gap-x-[18px] gap-y-2" data-testid="site-filing">
                {info.icpNo && (
                  <a href="https://beian.miit.gov.cn/" target="_blank" rel="noopener noreferrer" className={LINK} aria-label={`${t("icpNo")} ${info.icpNo}`}>
                    {info.icpNo}
                  </a>
                )}
                {info.psbNo && (
                  <a href={psbQueryUrl(info.psbNo)} target="_blank" rel="noopener noreferrer" className={`inline-flex items-center gap-1.5 ${LINK}`} aria-label={`${t("psbNo")} ${info.psbNo}`}>
                    {/* 官方备案图标，取自 beian.mps.gov.cn 页脚；装饰性，链接文字承载含义 */}
                    {/* eslint-disable-next-line @next/next/no-img-element */}
                    <img src="/brand/psb-filing.png" alt="" width={16} height={17} loading="lazy" decoding="async" />
                    {info.psbNo}
                  </a>
                )}
                {/* 主体信息在营业执照页完整公示，首页只放链接标识（cn-#114） */}
                {info.businessLicenseCreditCode && (
                  <Link href="/business-license" className={LINK} data-testid="business-license">{t("businessLicense")}</Link>
                )}
              </div>
            )}
          </div>
          <ul className="flex flex-wrap items-center gap-x-[18px] gap-y-2">
            {legal.map((l) => (
              <li key={l.href}>
                <Link href={l.href} className={LINK}>{tl(`links.${l.key}`)}</Link>
              </li>
            ))}
            {legalPages && !china && (
              <li>
                <Link href="/privacy-choices" className={`inline-flex items-center gap-1 ${LINK}`}>
                  {t.rich("yourPrivacyChoices", { privacyChoicesIcon: () => <PrivacyChoicesIcon /> })}</Link>
              </li>
            )}
            <li>
              <CookieSettingsButton className={`${LINK} min-h-6`} />
            </li>
          </ul>
        </div>
      </nav>
    </footer>
  );
}
