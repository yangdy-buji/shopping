import Link from "next/link";
import { useTranslations } from "next-intl";
import { categoryHref, type CategoryNode, type Floor, type HomeHero } from "@/lib/catalog";
import { EmptyState } from "@/components/ui/states";
import { RecentlyViewedFloor } from "@/components/assets/recent-views";
import { HomeFloors } from "./home-floors";

/**
 * 中国站首页（用户 2026-12-24，cn-#112）：以商品为主。分类入口一行 → CMS 楼层（商品电脑上一行 6 件）→ 保障说明。
 * 没有品牌大图首屏；运营在后台配了“首屏文案”时显示为一条窄横幅，没配不显示。
 */
export function CnHome({
  brandName,
  hero,
  categories,
  floors,
  trust,
}: {
  brandName: string;
  hero?: HomeHero;
  categories: CategoryNode[];
  floors: Floor[];
  trust: React.ReactNode;
}) {
  const t = useTranslations("page.home");
  return (
    <div className="space-y-6 md:space-y-8" data-testid="cn-home">
      {hero ? <HeroStrip hero={hero} /> : <h1 className="sr-only">{brandName}</h1>}
      {categories.length > 0 && (
        <nav aria-label={t("shopByCategory")} data-testid="cn-home-categories">
          <ul className="flex gap-2.5 overflow-x-auto pb-1 md:flex-wrap md:gap-3 md:pb-0">
            {categories.map((c) => (
              <li key={c.id} className="flex-none">
                <Link
                  href={categoryHref(c)}
                  className="flex items-center gap-2.5 rounded-full bg-surface py-1.5 pl-1.5 pr-4 text-sm font-semibold text-ink hover:text-brand-700 md:pr-5 md:text-[15px]"
                >
                  {/* eslint-disable-next-line @next/next/no-img-element */}
                  <img src={c.image} alt="" width={44} height={44} className="h-11 w-11 rounded-full object-cover" />
                  {c.name}
                </Link>
              </li>
            ))}
          </ul>
        </nav>
      )}
      <div id="home-floors" className="scroll-mt-4">
        {floors.length > 0 ? (
          <HomeFloors floors={floors} dense />
        ) : (
          <div className="space-y-10">
            <EmptyState title={t("newArrivalsAreOnThe")} description={t("browseOurCategoriesOrSearch")} action={{ label: t("browseCategories"), href: "/c" }} />
            <RecentlyViewedFloor />
          </div>
        )}
      </div>
      {trust}
    </div>
  );
}

function HeroStrip({ hero }: { hero: HomeHero }) {
  const t = useTranslations("page.home");
  const cta = "inline-flex h-11 flex-none items-center rounded-full bg-brand-600 px-6 text-sm font-bold text-white transition-colors duration-150 hover:bg-brand-700";
  const link = hero.ctaLink ?? "#home-floors";
  const label = hero.ctaLabel ?? t("shopNow");
  return (
    <section aria-labelledby="hero-title" className="flex flex-wrap items-center justify-between gap-4 rounded-[var(--radius-card)] bg-warm-100 px-5 py-4 md:px-7">
      <div className="space-y-1">
        {hero.eyebrow && <p className="text-[13px] font-bold text-brand-700">{hero.eyebrow}</p>}
        <h1 id="hero-title" className="font-display text-xl font-extrabold md:text-2xl">
          {hero.titleLine1}
          {hero.titleLine2}
        </h1>
        {hero.body && <p className="text-sm text-ink-muted" data-testid="hero-body">{hero.body}</p>}
      </div>
      {link.startsWith("https://") ? <a href={link} className={cta}>{label}</a> : <Link href={link} className={cta}>{label}</Link>}
    </section>
  );
}
