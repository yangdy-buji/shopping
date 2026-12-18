import Link from "next/link";
import { useTranslations } from "next-intl";
import { SearchBox } from "@/components/catalog/search-box";
import { categoryHref, type CategoryNode } from "@/lib/catalog";
import { DEFAULT_SITE_PARAMS, freeShippingText, type SiteParams, type StoreFreeShipping } from "@/lib/site";
import { BrandMark, Wordmark } from "./brand-logo";
import { DeliveryZip } from "./delivery-zip";
import { DismissibleBar } from "./dismissible-bar";
import { HideOnCheckout, OnlyOnCheckout } from "./checkout-chrome";
import { HeaderActions } from "./header-actions";
import { TRUST_ICONS, TrustIcon } from "./trust-icon";

/** 页头顶层类目导航最多展示的前台类目数（其余从 “All categories” 进入）。 */
export const NAV_CATEGORY_LIMIT = 7;

/**
 * 顶部公告条（阳光黄，VS Mall 改版 #623）：包邮项只在有生效的全店满额包邮时出现（门槛读促销，不写死）；
 * 退货天数取站点设置（售后配置 aftersale.return-window-days，与资格判定同源；美国站 30、中国站 7，C5-2b）；“Ships from the US” 是一期事实
 * （只发美国本土、美国仓发货；中国站文案为“国内仓发货”）。
 */
export function AnnouncementBar({ freeShipping, site = DEFAULT_SITE_PARAMS }: { freeShipping: StoreFreeShipping | null; site?: SiteParams }) {
  const t = useTranslations("site.announcementBar");
  const ts = useTranslations("lib.site");
  const items = [
    freeShipping && freeShippingText(freeShipping, ts),
    t("returns", { days: String(site.returnWindowDays) }),
    t("shipsFromUs"),
  ].filter((x): x is string => !!x);
  const text = items.join(" · ");
  return (
    <DismissibleBar text={text} dismissLabel={t("dismiss")}>
      <p className="px-14 py-2.5 text-center text-sm font-medium text-ink" data-testid="announcement-bar">
        {text}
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
