import Link from "next/link";
import { RecentlyViewedFloor } from "@/components/assets/recent-views";
import { categoryHref, type CategoryNode, type Floor } from "@/lib/catalog";
import { ProductGrid } from "./product-card";
import clsx from "clsx";
import { useTranslations } from "next-intl";

/** 后端默认“新品”楼层的 id（HomeService.DEFAULT_FLOOR_ID：首页没有任何有效楼层时追加，不落库、标题为空，变更 iteration-5 #610）。 */
export const DEFAULT_FLOOR_ID = "0";

/**
 * 首页楼层（CMS 简版；VS Mall 改版 #626 新样式）：Banner、类目入口、商品楼层按运营配置的顺序渲染。
 * 最近浏览（买家端 #1，切片 U1）：按运营配置的位置；没配置楼层时放在最后，因为设计把它列为首页固定内容。优惠券入口依赖营销，一期不展示。
 * dense：中国站首页用，间距更紧、商品一行更多、轮播图更矮（cn-#112）。
 */
export function HomeFloors({ floors, dense = false }: { floors: Floor[]; dense?: boolean }) {
  return (
    <div className={dense ? "space-y-8 md:space-y-10" : "space-y-14 md:space-y-16"}>
      {floors.map((f, i) => {
        switch (f.type) {
          case "BANNER":
            return <BannerFloor key={f.id} floor={f} first={i === 0} dense={dense} />;
          case "CATEGORY_ENTRY":
            return <CategoryFloor key={f.id} floor={f} />;
          case "PRODUCT_LIST":
            return <ProductFloor key={f.id} floor={f} dense={dense} />;
          case "RECENTLY_VIEWED":
            return <RecentlyViewedFloor key={f.id} title={f.title} />;
          default:
            return null;
        }
      })}
      {!floors.some((f) => f.type === "RECENTLY_VIEWED") && <RecentlyViewedFloor />}
    </div>
  );
}

export function FloorTitle({ id, title }: { id: string; title?: string }) {
  return title ? (
    <h2 id={id} className="mb-6 font-display text-[22px] font-extrabold tracking-tight md:text-[28px]">
      {title}
    </h2>
  ) : null;
}

function BannerFloor({ floor, first, dense }: { floor: Floor; first: boolean; dense: boolean }) {
  const t = useTranslations("catalog.homeFloors");
  const banners = floor.banners ?? [];
  if (banners.length === 0) return null;
  return (
    <section aria-label={floor.title ?? t("featured")}>
      <ul className="grid gap-4 md:grid-cols-2 md:gap-6">
        {banners.map((b, i) => {
          // eslint-disable-next-line @next/next/no-img-element
          const img = <img src={b.image} alt={b.alt ?? ""} loading={first && i === 0 ? "eager" : "lazy"} className={clsx("w-full rounded-[var(--radius-panel)] object-cover", dense && "aspect-[3/1]")} />;
          return <li key={`${b.image}-${i}`}>{b.link ? <Link href={b.link}>{img}</Link> : img}</li>;
        })}
      </ul>
    </section>
  );
}

/** 圆形类目入口（首页“Shop by category”与 CMS 类目楼层共用）：没有图片的类目显示首字母圆。 */
export function CategoryCircles({ categories }: { categories: Pick<CategoryNode, "id" | "name" | "slug" | "image">[] }) {
  return (
    <ul className="grid grid-cols-4 gap-x-3 gap-y-6 md:gap-x-4 lg:grid-cols-8">
      {categories.map((c) => (
        <li key={c.id}>
          <Link href={categoryHref(c)} className="vs-zoom flex flex-col items-center gap-2.5 text-center text-[13px] font-semibold leading-tight md:gap-3 md:text-[15px] text-ink hover:text-brand-700">
            <span className="block aspect-square w-full max-w-[148px] overflow-hidden rounded-full bg-warm-100">
              {c.image ? (
                // eslint-disable-next-line @next/next/no-img-element
                <img src={c.image} alt="" loading="lazy" className="h-full w-full object-cover" />
              ) : (
                <span aria-hidden="true" className="flex h-full w-full items-center justify-center font-display text-3xl font-extrabold text-warning-700">
                  {(c.name ?? "").slice(0, 1)}
                </span>
              )}
            </span>
            <span>{c.name}</span>
          </Link>
        </li>
      ))}
    </ul>
  );
}

function CategoryFloor({ floor }: { floor: Floor }) {
  const t = useTranslations("catalog.homeFloors");
  const titleId = `floor-${floor.id}`;
  return (
    <section aria-labelledby={floor.title ? titleId : undefined} aria-label={floor.title ? undefined : t("categories")}>
      <FloorTitle id={titleId} title={floor.title} />
      <CategoryCircles categories={floor.categories ?? []} />
    </section>
  );
}

function ProductFloor({ floor, dense }: { floor: Floor; dense: boolean }) {
  const t = useTranslations("catalog.homeFloors");
  const titleId = `floor-${floor.id}`;
  // 默认“新品”楼层的标题由前端按语言给出
  const title = floor.title || (String(floor.id) === DEFAULT_FLOOR_ID ? t("newArrivals") : undefined);
  return (
    <section aria-labelledby={title ? titleId : undefined} aria-label={title ? undefined : t("products")}>
      <FloorTitle id={titleId} title={title} />
      <ProductGrid items={floor.items ?? []} label={title ?? t("products")} dense={dense} />
    </section>
  );
}
