import Link from "next/link";
import { RecentlyViewedFloor } from "@/components/assets/recent-views";
import { categoryHref, type Floor } from "@/lib/catalog";
import { ProductGrid } from "./product-card";
import { useTranslations } from "next-intl";

/**
 * 首页楼层（CMS 简版）：Banner、类目入口、商品楼层按运营配置的顺序渲染。
 * 最近浏览（买家端 #1，切片 U1）：按运营配置的位置；没配置楼层时放在最后，因为设计把它列为首页固定内容。优惠券入口依赖营销，一期不展示。
 */
export function HomeFloors({ floors }: { floors: Floor[] }) {
  return (
    <div className="space-y-10">
      {floors.map((f, i) => {
        switch (f.type) {
          case "BANNER":
            return <BannerFloor key={f.id} floor={f} first={i === 0} />;
          case "CATEGORY_ENTRY":
            return <CategoryFloor key={f.id} floor={f} />;
          case "PRODUCT_LIST":
            return <ProductFloor key={f.id} floor={f} />;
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

function FloorTitle({ id, title }: { id: string; title?: string }) {
  return title ? (
    <h2 id={id} className="mb-4 text-xl font-semibold">
      {title}
    </h2>
  ) : null;
}

function BannerFloor({ floor, first }: { floor: Floor; first: boolean }) {
  const t = useTranslations("catalog.homeFloors");
  const banners = floor.banners ?? [];
  if (banners.length === 0) return null;
  return (
    <section aria-label={floor.title ?? t("featured")}>
      <ul className="grid gap-4 md:grid-cols-2">
        {banners.map((b, i) => {
          // eslint-disable-next-line @next/next/no-img-element
          const img = <img src={b.image} alt={b.alt ?? ""} loading={first && i === 0 ? "eager" : "lazy"} className="w-full rounded-lg object-cover" />;
          return <li key={`${b.image}-${i}`}>{b.link ? <Link href={b.link}>{img}</Link> : img}</li>;
        })}
      </ul>
    </section>
  );
}

function CategoryFloor({ floor }: { floor: Floor }) {
  const t = useTranslations("catalog.homeFloors");
  const titleId = `floor-${floor.id}`;
  return (
    <section aria-labelledby={floor.title ? titleId : undefined} aria-label={floor.title ? undefined : t("categories")}>
      <FloorTitle id={titleId} title={floor.title} />
      <ul className="grid grid-cols-3 gap-4 md:grid-cols-6">
        {(floor.categories ?? []).map((c) => (
          <li key={c.id}>
            <Link href={categoryHref(c)} className="flex flex-col items-center gap-2 text-center hover:underline">
              {c.image && (
                // eslint-disable-next-line @next/next/no-img-element
                <img src={c.image} alt="" loading="lazy" className="h-16 w-16 rounded-full object-cover" />
              )}
              <span>{c.name}</span>
            </Link>
          </li>
        ))}
      </ul>
    </section>
  );
}

function ProductFloor({ floor }: { floor: Floor }) {
  const t = useTranslations("catalog.homeFloors");
  const titleId = `floor-${floor.id}`;
  return (
    <section aria-labelledby={floor.title ? titleId : undefined} aria-label={floor.title ? undefined : t("products")}>
      <FloorTitle id={titleId} title={floor.title} />
      <ProductGrid items={floor.items ?? []} label={floor.title ?? t("products")} />
    </section>
  );
}
