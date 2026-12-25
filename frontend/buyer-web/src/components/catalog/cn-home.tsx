import Link from "next/link";
import { useTranslations } from "next-intl";
import { RecentlyViewedFloor } from "@/components/assets/recent-views";
import { EmptyState } from "@/components/ui/states";
import { categoryHref, type CategoryNode, type Floor, type HomeHero } from "@/lib/catalog";
import { CnProductCard } from "./cn-product-card";
import { DEFAULT_FLOOR_ID, HomeFloors } from "./home-floors";
import { ProductGrid } from "./product-card";

/** 精选版式的件数：第一个商品楼层恰好这么多件时，第 1 件大图、其余四件两行两列（运营用楼层件数控制，cn-#113）。 */
export const SHOWCASE_SIZE = 5;

/**
 * 中国站首页（用户 2026-12-24 以商品为主 cn-#112；2026-12-25 要精致 cn-#113）：一行标语与分类 → 精选 → 各分类楼层 → 最近浏览 → 保障说明。
 * 没有品牌大图。标语缺省用内置文案，运营在后台配了“首屏文案”就用配置的。
 */
export function CnHome({
  hero,
  categories,
  entries,
  floors,
  trust,
}: {
  hero?: HomeHero;
  /** 前台类目树的顶层：楼层标题与顶层类目同名时给“查看全部”。 */
  categories: CategoryNode[];
  /** 标语右侧的分类入口。 */
  entries: CategoryNode[];
  floors: Floor[];
  trust: React.ReactNode;
}) {
  const t = useTranslations("page.home");
  const firstProducts = floors.findIndex((f) => f.type === "PRODUCT_LIST");
  return (
    <div className="space-y-8 md:space-y-10" data-testid="cn-home">
      <div className="flex flex-col gap-4 md:flex-row md:items-end md:justify-between md:gap-10">
        <Tagline hero={hero} />
        {entries.length > 0 && (
          <nav aria-label={t("shopByCategory")} data-testid="cn-home-categories" className="min-w-0">
            <ul className="flex gap-x-6 gap-y-1 overflow-x-auto whitespace-nowrap text-[15px] md:flex-wrap md:justify-end">
              {entries.map((c) => (
                <li key={c.id}>
                  <Link href={categoryHref(c)} className="inline-flex min-h-9 items-center text-ink-muted underline-offset-8 hover:text-ink hover:underline">
                    {c.name}
                  </Link>
                </li>
              ))}
            </ul>
          </nav>
        )}
      </div>
      <div id="home-floors" className="scroll-mt-4 space-y-14 md:space-y-20">
        {floors.map((f, i) =>
          f.type === "PRODUCT_LIST" ? (
            <CnProductFloor key={f.id} floor={f} showcase={i === firstProducts && f.items?.length === SHOWCASE_SIZE} categories={categories} />
          ) : f.type === "RECENTLY_VIEWED" ? (
            <RecentlyViewedFloor key={f.id} title={f.title} />
          ) : f.type === "BANNER" || f.type === "CATEGORY_ENTRY" ? (
            <HomeFloors key={f.id} floors={[f]} recent={false} />
          ) : null,
        )}
        {floors.length === 0 && (
          <EmptyState title={t("newArrivalsAreOnThe")} description={t("browseOurCategoriesOrSearch")} action={{ label: t("browseCategories"), href: "/c" }} />
        )}
        {!floors.some((f) => f.type === "RECENTLY_VIEWED") && <RecentlyViewedFloor />}
      </div>
      {trust}
    </div>
  );
}

function Tagline({ hero }: { hero?: HomeHero }) {
  const t = useTranslations("page.home");
  const text = hero ? `${hero.titleLine1}${hero.titleLine2 ?? ""}` : `${t("sloganLine1")}${t("sloganLine2")}`;
  const link = hero?.ctaLink;
  const cls = "inline-block pt-1 text-sm text-brand-700 underline underline-offset-4";
  return (
    <div className="space-y-1.5">
      {hero?.eyebrow && <p className="text-[13px] text-ink-muted">{hero.eyebrow}</p>}
      <h1 className="text-2xl font-semibold tracking-tight md:text-[32px] md:leading-tight">{text}</h1>
      {hero?.body && <p className="text-[15px] text-ink-muted" data-testid="hero-body">{hero.body}</p>}
      {link &&
        (link.startsWith("https://") ? (
          <a href={link} className={cls}>{hero.ctaLabel ?? t("shopNow")}</a>
        ) : (
          <Link href={link} className={cls}>{hero.ctaLabel ?? t("shopNow")}</Link>
        ))}
    </div>
  );
}

function CnProductFloor({ floor, showcase, categories }: { floor: Floor; showcase: boolean; categories: CategoryNode[] }) {
  const t = useTranslations("catalog.homeFloors");
  const items = floor.items ?? [];
  if (items.length === 0) return null;
  const titleId = `floor-${floor.id}`;
  const title = floor.title || (String(floor.id) === DEFAULT_FLOOR_ID ? t("newArrivals") : undefined);
  const category = categories.find((c) => c.name && c.name === title);
  return (
    <section aria-labelledby={title ? titleId : undefined} aria-label={title ? undefined : t("products")}>
      {title && (
        <div className="mb-5 flex items-baseline justify-between gap-4 md:mb-7">
          <h2 id={titleId} className="text-xl font-semibold tracking-tight md:text-2xl">{title}</h2>
          {category && (
            <Link href={categoryHref(category)} aria-label={t("viewAllOf", { name: title })} className="flex-none text-sm text-ink-muted underline-offset-4 hover:text-ink hover:underline">
              {t("viewAll")}
            </Link>
          )}
        </div>
      )}
      {showcase ? (
        <ul aria-label={title ?? t("products")} data-testid="cn-showcase" className="grid grid-cols-2 gap-x-3 gap-y-8 md:gap-x-6 lg:grid-cols-4 lg:grid-rows-2">
          {items.map((item, i) => (
            <li key={item.productId} className={i === 0 ? "col-span-2 lg:row-span-2" : undefined}>
              <CnProductCard item={item} priority={i < 3} feature={i === 0} />
            </li>
          ))}
        </ul>
      ) : (
        <ProductGrid items={items} label={title ?? t("products")} china />
      )}
    </section>
  );
}
