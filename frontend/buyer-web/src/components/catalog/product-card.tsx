import { formatMoney as format, type Money } from "@yuanyuan/api-client";
import clsx from "clsx";
import Link from "next/link";
import { hasStrikePrice, productHref, quickAddMode, type ItemCard, type MoneyDto } from "@/lib/catalog";
import { CARD_ASPECT, CHINA_SITE } from "@/lib/card-image";
import { useTranslations } from "next-intl";
import { CardFavoriteButton } from "./card-favorite-button";
import { CardQuickAdd } from "./card-quick-add";
import { CnProductCard } from "./cn-product-card";
import { DEFAULT_LOCALE } from "@/i18n/config";

function formatMoney(m: MoneyDto): string {
  // 按站点语言格式化（zh-CN 显示 ¥；C5-2b）
  return format({ amount: m.amount ?? "0", currency: m.currency ?? "USD" } satisfies Money, DEFAULT_LOCALE);
}

/**
 * 列表商品卡（代表变体；VS Mall 改版 #627：4:5（中国站 1:1，cn-#112）圆角 20 大图、悬停图片放大、收藏按钮，信息少而清楚）。
 * 只展示索引价格与划线价（价格模型判定有效时才有）；隐藏价格的商品显示“加入购物车查看价格”；同款多规格显示“N options”；
 * 多商家时显示“N sellers, from $X”（一期自营只显示价格）；活动标签来自索引（营销活动标签）。
 * 卡片不显示评分、材质、颜色色点与发货时效：索引卡片（ItemCardView）没有这些字段，不做假数据。
 * 底部一键加购（变更 iteration-5 #690）：单规格有货的实物直接“Add to cart”，多规格为“Choose options”去详情页。
 */
export function ProductCard({ item, priority = false }: { item: ItemCard; priority?: boolean }) {
  const tr = useTranslations("catalog.productCard");
  const price = item.minPrice;
  const strike = item.minStrikePrice;
  const href = productHref(item);
  const title = item.title ?? "";
  const tq = useTranslations("catalog.cardQuickAdd");
  const mode = quickAddMode(item);
  return (
    <article className="vs-zoom relative flex h-full flex-col gap-2">
      <Link href={href} className="group flex flex-col gap-2.5 text-ink">
        <div className={clsx(CARD_ASPECT, "overflow-hidden rounded-[var(--radius-card)] bg-line")}>
          {item.mainImage && (
            // 图片来自对象存储 / CDN，域名按环境变化，暂不经 next/image 优化
            // eslint-disable-next-line @next/next/no-img-element
            <img
              src={item.mainImage}
              alt={title}
              loading={priority ? "eager" : "lazy"}
              fetchPriority={priority ? "high" : "auto"}
              decoding="async"
              width={600}
              height={750}
              className="h-full w-full object-cover"
            />
          )}
        </div>
        <div className="flex flex-col gap-1">
          {item.brandName && <p className="text-sm text-ink-muted">{item.brandName}</p>}
          <h3 className="line-clamp-2 text-base font-medium leading-snug group-hover:text-brand-700 group-hover:underline">{title}</h3>
        </div>
      </Link>
      {/* 收藏按钮叠在图片右下角，但不放进链接里（交互元素不能嵌套）：覆盖层与图片同比例 */}
      {item.productId && (
        <div className={clsx(CARD_ASPECT, "pointer-events-none absolute inset-x-0 top-0 flex items-end justify-end p-3.5")}>
          <div className="pointer-events-auto">
            <CardFavoriteButton productId={item.productId} title={title} />
          </div>
        </div>
      )}
      <div className="space-y-1 text-sm">
        {item.priceHidden || !price ? (
          <p className="font-semibold">{tr("addToCartToSee")}</p>
        ) : (
          <p className="flex flex-wrap items-baseline gap-x-2">
            {(item.offerCount ?? 1) > 1 && <span className="text-ink-muted">{tr("sellersFrom", { offerCount: String(item.offerCount ?? "") })}</span>}
            <span className="text-lg font-bold text-ink">{formatMoney(price)}</span>
            {hasStrikePrice(strike, price) && (
              <span className="text-ink-muted">
                <span className="sr-only">{tr("listPrice")}</span>
                <s>{formatMoney(strike)}</s>
              </span>
            )}
          </p>
        )}
        {(item.variantCount ?? 1) > 1 && <p className="text-ink-muted">{tr("options", { variantCount: String(item.variantCount ?? "") })}</p>}
        {!item.inStock && <p className="font-medium text-warning-700">{tr("currentlyUnavailable")}</p>}
        {item.tags && item.tags.length > 0 && (
          <ul className="flex flex-wrap gap-1.5 pt-0.5" aria-label={tr("promotions")}>
            {item.tags.map((t) => (
              <li key={t} className="rounded-full bg-brand-50 px-2.5 py-1 text-xs font-semibold text-brand-700">
                {t}
              </li>
            ))}
          </ul>
        )}
      </div>
      {mode === "add" && item.lowestOfferId && (
        <CardQuickAdd offerId={item.lowestOfferId} href={href} title={title} price={item.priceHidden ? null : price} />
      )}
      {mode === "options" && (
        <div className="mt-auto pt-1">
          <Link
            href={href}
            aria-label={tq("chooseOptionsLabel", { title })}
            data-testid="card-choose-options"
            className="inline-flex h-10 items-center rounded-full border-[1.5px] border-brand-600 bg-surface px-4 text-sm font-bold text-brand-700 transition-colors duration-150 hover:bg-brand-600 hover:text-white hover:no-underline"
          >
            {tq("chooseOptions")}
          </Link>
        </div>
      )}
    </article>
  );
}

/**
 * 商品网格：手机 2 列、平板 3 列、桌面 4 列，列表页（搜索 / 类目）与首页楼层、推荐同一套。
 * 列表页原为桌面 3 列（VS Mall 改版 #628），一屏只能看到一行；用户 2026-12-06 决定改为 4 列（iteration-5 #808）。
 * 中国站用自己的商品卡（CnProductCard，cn-#113），列数一致。
 */
export function ProductGrid({ items, label, china = CHINA_SITE }: { items: ItemCard[]; label: string; china?: boolean }) {
  return (
    <ul
      aria-label={label}
      className={clsx("grid grid-cols-2 md:grid-cols-3 lg:grid-cols-4", china ? "gap-x-3 gap-y-8 md:gap-x-6 md:gap-y-12" : "gap-x-4 gap-y-8 md:gap-x-6 md:gap-y-10")}
    >
      {items.map((item, i) => (
        <li key={item.productId}>
          {china ? <CnProductCard item={item} priority={i < 4} /> : <ProductCard item={item} priority={i < 4} />}
        </li>
      ))}
    </ul>
  );
}
