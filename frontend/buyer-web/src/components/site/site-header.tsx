import Link from "next/link";
import { useTranslations } from "next-intl";
import { SearchBox } from "@/components/catalog/search-box";
import { categoryHref, type CategoryNode } from "@/lib/catalog";
import { POLICY_FACTS } from "@/lib/legal";
import { freeShippingText, type StoreFreeShipping } from "@/lib/site";
import { BrandMark, Wordmark } from "./brand-logo";
import { DeliveryZip } from "./delivery-zip";
import { DismissibleBar } from "./dismissible-bar";
import { HeaderActions } from "./header-actions";

/** 页头顶层类目导航最多展示的前台类目数（其余从 “All categories” 进入）。 */
export const NAV_CATEGORY_LIMIT = 7;

/**
 * 顶部公告条（阳光黄，VS Mall 改版 #623）：包邮项只在有生效的全店满额包邮时出现（门槛读促销，不写死）；
 * 退货天数与政策页同源（POLICY_FACTS.returnWindowDays）；“Ships from the US” 是一期事实（只发美国本土、美国仓发货）。
 */
export function AnnouncementBar({ freeShipping }: { freeShipping: StoreFreeShipping | null }) {
  const t = useTranslations("site.announcementBar");
  const ts = useTranslations("lib.site");
  const items = [
    freeShipping && freeShippingText(freeShipping, ts),
    t("returns", { days: String(POLICY_FACTS.returnWindowDays) }),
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
export function SiteHeader({ categories }: { categories: CategoryNode[] }) {
  const t = useTranslations("page.layout");
  const top = categories.slice(0, NAV_CATEGORY_LIMIT);
  return (
    <header className="border-b border-line bg-surface-muted">
      <div className="mx-auto flex max-w-[1280px] flex-wrap items-center gap-x-6 gap-y-3 px-4 pb-3 pt-4 md:px-6 md:pt-5">
        {/* 名称用读屏文字而非 aria-label：标志里有可见的 “VS / vsmall.cc” 字样，aria-label 与之不符会触发 axe label-content-name-mismatch */}
        <Link href="/" className="flex items-center gap-2.5 text-ink hover:no-underline">
          <BrandMark />
          <Wordmark />
          <span className="sr-only">{t("homeLabel")}</span>
        </Link>
        <div className="order-3 w-full md:order-none md:w-auto md:flex-[1_1_420px]">
          <SearchBox />
        </div>
        <div className="ml-auto flex min-w-0 items-center gap-3">
          <DeliveryZip />
          <HeaderActions label={t("account")} />
        </div>
      </div>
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
    </header>
  );
}
