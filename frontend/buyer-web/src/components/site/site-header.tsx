import Link from "next/link";
import { useTranslations } from "next-intl";
import { SearchBox } from "@/components/catalog/search-box";
import { categoryHref, type CategoryNode } from "@/lib/catalog";
import { DEFAULT_SITE_PARAMS, type SiteAnnouncement, type SiteParams } from "@/lib/site";
import { BrandMark, Wordmark } from "./brand-logo";
import { DeliveryZip } from "./delivery-zip";
import { DismissibleBar } from "./dismissible-bar";
import { HideOnCheckout, OnlyOnCheckout } from "./checkout-chrome";
import { HeaderActions } from "./header-actions";
import { TRUST_ICONS, TrustIcon } from "./trust-icon";

/** 页头顶层类目导航最多展示的前台类目数（其余从 “All categories” 进入）。 */
export const NAV_CATEGORY_LIMIT = 7;

/**
 * 顶部公告条（阳光黄，VS Mall 改版 #623；内容改由 CMS 配置，变更 iteration-5 #1044）：运营在管理后台“首页配置 / 顶部公告”里
 * 配了生效的公告就显示它，没有就不显示公告条——不再由前端把包邮门槛、退货天数、发货地拼成一句（退货与发货承诺因商品而异，
 * 不能当全站承诺）。带链接时整句可点：站内路径用 Link，站外 https 新窗口打开。
 */
export function AnnouncementBar({ announcement }: { announcement?: SiteAnnouncement }) {
  const t = useTranslations("site.announcementBar");
  if (!announcement) return null;
  const { text, link } = announcement;
  const cls = "px-14 py-2.5 text-center text-sm font-medium text-ink";
  return (
    <DismissibleBar text={text} dismissLabel={t("dismiss")}>
      <p className={cls} data-testid="announcement-bar">
        {!link ? (
          text
        ) : link.startsWith("/") ? (
          <Link href={link} className="underline underline-offset-2 hover:no-underline">
            {text}
          </Link>
        ) : (
          <a href={link} target="_blank" rel="noopener noreferrer" className="underline underline-offset-2 hover:no-underline">
            {text}
          </a>
        )}
      </p>
    </DismissibleBar>
  );
}

/**
 * 页头（VS Mall 改版 #622）：奶油底、VS 标志与 vsmall.cc 字标、青绿描边搜索框、账户 / 收藏 / 购物车图标、顶层前台类目导航。
 * 类目取前台类目树的顶层（缓存 60 秒）；取不到时只留 “All categories”。
 */
export function SiteHeader({ categories, site = DEFAULT_SITE_PARAMS }: { categories: CategoryNode[]; site?: SiteParams }) {
  const t = useTranslations("page.layout");
  const top = categories.slice(0, NAV_CATEGORY_LIMIT);
  return (
    <header className="border-b border-line bg-surface-muted">
      <div className="mx-auto flex max-w-[1280px] flex-wrap items-center gap-x-3 gap-y-3 px-4 pb-3 pt-3 md:gap-x-6 md:px-6 md:pt-5">
        {/* 名称用读屏文字而非 aria-label：标志里有可见的 “VS / vsmall.cc” 字样，aria-label 与之不符会触发 axe label-content-name-mismatch */}
        <Link href="/" className="flex items-center gap-2.5 text-ink hover:no-underline">
          <BrandMark />
          <Wordmark text={site.brandWordmark} />
          <span className="sr-only">{t("homeLabel")}</span>
        </Link>
        <HideOnCheckout>
          <div className="order-3 w-full md:order-none md:w-auto md:flex-[1_1_420px]">
            <SearchBox />
          </div>
        </HideOnCheckout>
        <OnlyOnCheckout>
          <p className="flex items-center gap-2 text-[15px] font-semibold text-brand-700" data-testid="secure-checkout">
            <TrustIcon d={TRUST_ICONS.lock} size={18} />
            {t("secureCheckout")}
          </p>
        </OnlyOnCheckout>
        <div className="ml-auto flex min-w-0 items-center gap-1 md:gap-3">
          {/* 配送邮编是美国站的做法；中国站先不显示（预计送达在结算页按收货地址算，省市区选择后续再做；C5-2b） */}
          {site.country !== "CN" && (
            <HideOnCheckout>
              <DeliveryZip />
            </HideOnCheckout>
          )}
          <HideOnCheckout>
            <HeaderActions label={t("account")} />
          </HideOnCheckout>
          {/* 结算页手机上只留标志与“安全结算”，不再把账户 / 收藏 / 购物车挤到第二行（买家自测 2026-12-18；主流电商结算页同样收起） */}
          <OnlyOnCheckout>
            <div className="hidden sm:block">
              <HeaderActions label={t("account")} />
            </div>
          </OnlyOnCheckout>
        </div>
      </div>
      <HideOnCheckout>
      <nav aria-label={t("categoriesNav")} className="mx-auto max-w-[1280px] px-4 pb-3 md:px-6">
        <ul className="flex gap-x-7 gap-y-1.5 overflow-x-auto whitespace-nowrap text-[15px] font-medium md:flex-wrap md:overflow-visible">
          <li>
            <Link href="/c" className="inline-flex min-h-9 items-center text-ink hover:text-brand-700 hover:underline">
              {t("allCategories")}
            </Link>
          </li>
          {top.map((c) => (
            <li key={c.id}>
              <Link href={categoryHref(c)} className="inline-flex min-h-9 items-center text-ink hover:text-brand-700 hover:underline">
                {c.name}
              </Link>
            </li>
          ))}
        </ul>
      </nav>
      </HideOnCheckout>
    </header>
  );
}
