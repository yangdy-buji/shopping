import Link from "next/link";
import { RecentlyViewedFloor } from "@/components/assets/recent-views";
import { CnHome } from "@/components/catalog/cn-home";
import { CategoryCircles, HomeFloors } from "@/components/catalog/home-floors";
import { JsonLd, websiteJsonLd } from "@/components/seo/json-ld";
import { TRUST_ICONS, TrustIcon } from "@/components/site/trust-icon";
import { EmptyState } from "@/components/ui/states";
import { catalogApi, categoryEntries, categoryHref, parseHomeHero, type CategoryNode, type Floor } from "@/lib/catalog";
import { freeShippingTitle, getSiteSettings, getStoreFreeShipping, type StoreFreeShipping } from "@/lib/site";
import { useTranslations } from "next-intl";
import { getTranslations } from "next-intl/server";
import { ScopedMessages } from "@/i18n/scoped-messages";

/**
 * 首页（VS Mall 改版 #626）：固定品牌首屏、四项保障、圆形类目入口、CMS 楼层、服饰故事区、About VS Goods（VS / GOODS / COM 卡片，2026-12-21）。
 * 中国站是另一套以商品为主的布局（CnHome，cn-#112），不显示品牌首屏、故事区与 About。
 * 渲染与缓存：每次请求服务端渲染，后端数据经 fetch 缓存 60 秒（lib/catalog）。不用 ISR：构建时连不上后端，预渲染出的
 * 降级页（楼层空态）会在每次部署 / 重启后先发给第一个访客（验收跟进 #686）。接口不可用时各区降级，不让页面失败。
 * 首屏与故事区图片是静态品牌内容（public/brand，取自官网“同类商品示意图”，上线前需确认授权或换实拍）。
 */
export const dynamic = "force-dynamic";

/** 按名称或 slug 找“服饰”顶层类目，给故事区的按钮用；找不到不显示按钮。中国站类目是中文名（服饰 / 服装）。 */
function findApparel(categories: CategoryNode[]): CategoryNode | undefined {
  return categories.find((c) => /apparel|clothing|服饰|服装/i.test(`${c.slug ?? ""} ${c.name ?? ""}`));
}

const ICONS = TRUST_ICONS;

/** 退货天数取站点设置（与售后资格判定同源，C5-2b）。 */
function TrustStrip({ freeShipping, returnWindowDays, plain = false }: { freeShipping: StoreFreeShipping | null; returnWindowDays: number; /** 中国站：放在商品下面，一条分隔线、没有卡片底（缺省向上叠住首屏大图） */ plain?: boolean }) {
  const t = useTranslations("page.home");
  const ts = useTranslations("lib.site");
  const days = String(returnWindowDays);
  const items: { key: string; icon: string; title: string; sub: string; href?: string }[] = [
    ...(freeShipping
      ? [{ key: "ship", icon: ICONS.truck, title: freeShippingTitle(freeShipping, ts), sub: freeShipping.standardOnly ? t("trustShipSubStandard") : t("trustShipSub") }]
      : []),
    { key: "returns", icon: ICONS.returns, title: t("trustReturnsTitle", { days }), sub: t("trustReturnsSub", { days }) },
    { key: "secure", icon: ICONS.lock, title: t("trustSecureTitle"), sub: t("trustSecureSub") },
    { key: "help", icon: ICONS.help, title: t("trustHelpTitle"), sub: t("trustHelpSub"), href: "/help" },
  ];
  const row = plain ? "flex items-start gap-3" : "flex items-center gap-3.5 px-5 py-[18px]";
  return (
    <section aria-label={t("whyShopWithUs")} className={plain ? "border-t border-line pt-8 md:pt-10" : "relative z-10 -mt-2 md:-mt-8"}>
      <ul className={plain ? "grid gap-x-10 gap-y-6 md:auto-cols-fr md:grid-flow-col" : "grid gap-4 sm:grid-cols-2 lg:grid-cols-4"} data-testid="trust-strip">
        {items.map((i) => {
          const body = (
            <>
              <span className={plain ? "flex-none pt-0.5 text-ink-muted" : "flex h-11 w-11 flex-none items-center justify-center rounded-full bg-brand-50 text-brand-600"}>
                <TrustIcon d={i.icon} />
              </span>
              <span className="flex flex-col gap-0.5">
                <strong className="text-[15px] font-semibold text-ink">{i.title}</strong>
                <span className="text-[13px] text-ink-muted">{i.sub}</span>
              </span>
            </>
          );
          return (
            <li key={i.key} className={plain ? undefined : "rounded-[var(--radius-card)] bg-surface"}>
              {i.href ? (
                <Link href={i.href} className={`${row} hover:[&_strong]:text-brand-700 hover:[&_strong]:underline`}>
                  {body}
                </Link>
              ) : (
                <div className={row}>{body}</div>
              )}
            </li>
          );
        })}
      </ul>
    </section>
  );
}

const PRIMARY = "inline-flex h-[52px] items-center rounded-full bg-brand-600 px-7 text-base font-bold text-white transition-colors duration-150 hover:bg-brand-700";
const SECONDARY =
  "inline-flex h-[52px] items-center rounded-full border-[1.5px] border-brand-600 bg-surface px-6 text-base font-bold text-brand-600 transition-colors duration-150 hover:bg-brand-50";
const EYEBROW = "text-[13px] font-bold uppercase tracking-[0.8px] text-brand-700";

export default async function HomePage() {
  const t = await getTranslations("page.home");
  const [home, categories, freeShipping, settings] = await Promise.all([
    catalogApi
      .home()
      .then((h) => ({ floors: Array.isArray(h?.floors) ? (h.floors as Floor[]) : [], hero: parseHomeHero((h as { hero?: unknown } | null)?.hero) }))
      .catch(() => ({ floors: [] as Floor[], hero: undefined })),
    catalogApi
      .categories()
      .then((c) => (Array.isArray(c) ? c : []))
      .catch(() => [] as CategoryNode[]),
    getStoreFreeShipping(),
    getSiteSettings(),
  ]);
  const floors = home.floors;
  if (settings.site.country === "CN") {
    return (
      <ScopedMessages route="home">
        <JsonLd data={websiteJsonLd(settings.site.brandName)} />
        <CnHome
          hero={home.hero}
          categories={categories}
          entries={categoryEntries(categories).slice(0, 8)}
          floors={floors}
          trust={<TrustStrip freeShipping={freeShipping} returnWindowDays={settings.site.returnWindowDays} plain />}
        />
      </ScopedMessages>
    );
  }
  // 首屏文案：运营在后台“首屏文案”配了就用配置的（整组替换，没填的段不显示），没配用内置文案（变更 iteration-5 #1045）
  const hero = home.hero ?? {
    eyebrow: t("heroEyebrow"),
    titleLine1: t("sloganLine1"),
    titleLine2: t("sloganLine2"),
    body: t("heroBody"),
  };
  const heroCtaLink = hero.ctaLink ?? (floors.length > 0 ? "#home-floors" : "/c");
  const withImage = categoryEntries(categories);
  const apparel = findApparel(categories);
  return (
    <ScopedMessages route="home">
    <div className="space-y-14 md:space-y-16">
      <JsonLd data={websiteJsonLd(settings.site.brandName)} />

      <section aria-labelledby="hero-title" className="relative overflow-hidden rounded-[var(--radius-panel)] bg-line md:flex md:min-h-[560px] md:items-center">
        {/* 首屏 LCP 图：预加载、不懒加载；静态品牌图，不经图片优化（与商品图一致，设计变更 #95）。2026-12-21 起为自绘品牌色抽象图（原图取自官网示意图、授权不明，handoff P0），有实拍图后替换 public/brand/ */}
        {/* eslint-disable-next-line @next/next/no-img-element */}
        <img
          src="/brand/home.webp"
          alt={t("heroImageAlt")}
          width={1536}
          height={1024}
          fetchPriority="high"
          loading="eager"
          decoding="async"
          className="aspect-[3/2] w-full object-cover md:absolute md:inset-0 md:aspect-auto md:h-full"
        />
        <div className="relative flex flex-col gap-[18px] bg-surface-muted p-6 md:m-10 md:max-w-[480px] md:rounded-[var(--radius-panel)] md:p-10 md:shadow-[0_12px_40px_rgba(58,42,34,0.12)]">
          {hero.eyebrow && (
            <span className="self-start rounded-full bg-warm-100 px-3 py-1.5 text-[13px] font-bold uppercase tracking-[0.8px] text-ink">{hero.eyebrow}</span>
          )}
          <h1 id="hero-title" className="font-display text-4xl font-extrabold leading-[1.08] tracking-[-1.2px] md:text-5xl">
            {hero.titleLine1}
            {hero.titleLine2 && (
              <>
                {" "}
                <br />
                <span className="text-brand-600">{hero.titleLine2}</span>
              </>
            )}
          </h1>
          {hero.body && <p className="text-[17px] leading-relaxed text-ink-muted" data-testid="hero-body">{hero.body}</p>}
          <div className="flex flex-wrap gap-3">
            {heroCtaLink.startsWith("https://") ? (
              <a href={heroCtaLink} className={PRIMARY}>{hero.ctaLabel ?? t("shopNow")}</a>
            ) : (
              <Link href={heroCtaLink} className={PRIMARY}>{hero.ctaLabel ?? t("shopNow")}</Link>
            )}
            <Link href="/c" className={SECONDARY}>{t("browseCategories")}</Link>
          </div>
        </div>
      </section>

      <TrustStrip freeShipping={freeShipping} returnWindowDays={settings.site.returnWindowDays} />

      {withImage.length > 0 && (
        <section aria-labelledby="cat-title">
          <h2 id="cat-title" className="mb-6 font-display text-[22px] font-extrabold tracking-tight md:text-[28px]">{t("shopByCategory")}</h2>
          <CategoryCircles categories={withImage.slice(0, 12)} />
        </section>
      )}

      <div id="home-floors" className="scroll-mt-4">
        {floors.length > 0 ? (
          <HomeFloors floors={floors} />
        ) : (
          <div className="space-y-14">
            <EmptyState
              title={t("newArrivalsAreOnThe")}
              description={t("browseOurCategoriesOrSearch")}
              action={{ label: t("browseCategories"), href: "/c" }}
            />
            <RecentlyViewedFloor />
          </div>
        )}
      </div>

      {/* 故事区讲的是服饰：没有服饰类目就整块不显示，不给买家看店里没有的品类（买家视角 review 2026-12-22，cn-#84） */}
      {apparel && (
      <section aria-labelledby="story-title" className="grid overflow-hidden rounded-[var(--radius-panel)] bg-warm-100 md:grid-cols-2">
        {/* eslint-disable-next-line @next/next/no-img-element */}
        <img src="/brand/apparel.webp" alt={t("storyImageAlt")} width={1536} height={1024} loading="lazy" decoding="async" className="h-full min-h-[280px] w-full object-cover md:min-h-[420px]" />
        <div className="flex flex-col justify-center gap-[18px] px-6 py-10 md:px-12 md:py-14">
          <span className={EYEBROW}>{t("storyEyebrow")}</span>
          <h2 id="story-title" className="font-display text-[28px] font-extrabold leading-[1.12] tracking-[-0.8px] md:text-4xl">
            {t("storyTitleLine1")}{" "}
            <br />
            {t("storyTitleLine2")}
          </h2>
          <p className="max-w-[440px] text-[17px] leading-relaxed text-ink-muted">{t("storyBody")}</p>
          <Link href={categoryHref(apparel)} className={`${PRIMARY} self-start`}>{t("storyCta")}</Link>
        </div>
      </section>
      )}

      {/* “关于”讲的是 VoyageSeek 的全球商城与跨境电商，只属于美国站；中国站是另一个经营主体与品牌，不显示（cn-#84） */}
      {settings.site.country !== "CN" && (
      <section aria-labelledby="about-title" className="grid items-center gap-10 border-t border-line pt-14 lg:grid-cols-2">
        <div className="flex flex-col gap-3.5">
          <span className={EYEBROW}>{t("aboutEyebrow")}</span>
          <h2 id="about-title" className="font-display text-[28px] font-extrabold leading-[1.15] tracking-[-0.5px] md:text-[34px]">
            {t("aboutTitleLine1")}{" "}
            <br />
            {t("aboutTitleLine2")}
          </h2>
          <p className="text-base leading-[1.7] text-ink-muted">{t("aboutBody")}</p>
        </div>
        <ul className="grid gap-4 sm:grid-cols-3">
          {(
            [
              { key: "vs", bg: "bg-brand-50", fg: "text-brand-600" },
              { key: "mall", bg: "bg-warm-100", fg: "text-warning-700" },
              { key: "cc", bg: "bg-coral-50", fg: "text-coral-700" },
            ] as const
          ).map((c) => (
            <li key={c.key} className={`flex flex-col gap-2 rounded-[var(--radius-card)] p-[22px] ${c.bg}`}>
              <span className={`font-display text-[30px] font-extrabold ${c.fg}`}>{t(`about.${c.key}.mark`)}</span>
              <span className="text-sm font-semibold">{t(`about.${c.key}.name`)}</span>
              <span className="text-[13px] leading-normal text-ink-muted">{t(`about.${c.key}.text`)}</span>
            </li>
          ))}
        </ul>
      </section>
      )}
    </div>
    </ScopedMessages>
  );
}
