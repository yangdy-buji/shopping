import clsx from "clsx";
import { formatMoney, type Money } from "@yuanyuan/api-client";
import Link from "next/link";
import { useTranslations } from "next-intl";
import { hasStrikePrice, productHref, quickAddMode, type ItemCard, type MoneyDto } from "@/lib/catalog";
import { DEFAULT_LOCALE } from "@/i18n/config";
import { CardFavoriteButton } from "./card-favorite-button";
import { CardQuickAdd } from "./card-quick-add";

function money(m: MoneyDto): string {
  return formatMoney({ amount: m.amount ?? "0", currency: m.currency ?? "CNY" } satisfies Money, DEFAULT_LOCALE);
}

/**
 * 中国站商品卡（用户 2026-12-25：首页要精致，cn-#113）：图片统一放在同一种浅底上（正片叠底，白底图与场景图放一起不花），
 * 标题与价格从简，加购是价格旁的圆形图标按钮，收藏按钮电脑上悬停或键盘聚焦时才出现。
 * 判定（价格隐藏、能否一键加购）与美国站商品卡同源。feature：精选版式的大图卡，图片填满剩余高度。
 */
export function CnProductCard({ item, priority = false, feature = false }: { item: ItemCard; priority?: boolean; feature?: boolean }) {
  const t = useTranslations("catalog.productCard");
  const tq = useTranslations("catalog.cardQuickAdd");
  const href = productHref(item);
  const title = item.title ?? "";
  const price = item.minPrice;
  const strike = item.minStrikePrice;
  const mode = quickAddMode(item);
  return (
    <article className="group/card vs-zoom relative flex h-full flex-col" data-feature={feature || undefined}>
      <Link href={href} className={clsx("flex flex-col text-ink hover:no-underline", feature && "flex-1")}>
        <div className={clsx("aspect-square overflow-hidden rounded-[var(--radius-card)] bg-tile", feature && "lg:aspect-auto lg:min-h-0 lg:flex-1 lg:basis-0")}>
          {item.mainImage && (
            // 图片来自对象存储 / CDN，域名按环境变化，暂不经 next/image 优化
            // eslint-disable-next-line @next/next/no-img-element
            <img
              src={item.mainImage}
              alt={title}
              loading={priority ? "eager" : "lazy"}
              fetchPriority={priority ? "high" : "auto"}
              decoding="async"
              width={800}
              height={800}
              className="h-full w-full object-cover mix-blend-multiply"
            />
          )}
        </div>
        <h3 className={clsx("mt-3 line-clamp-2 font-normal leading-snug group-hover/card:text-brand-700", feature ? "text-base md:text-lg" : "text-sm md:text-[15px]")}>{title}</h3>
      </Link>
      {item.productId && (
        <div className="absolute right-2 top-2 transition-opacity duration-150 md:opacity-0 md:focus-within:opacity-100 md:group-hover/card:opacity-100">
          <CardFavoriteButton productId={item.productId} title={title} subtle />
        </div>
      )}
      {/* 价格行贴底：同一行标题一行、两行的卡片，价格与加购按钮仍对齐 */}
      <div className={clsx("flex items-end justify-between gap-2 pt-1.5", !feature && "mt-auto")}>
        <div className="min-w-0 space-y-1 pb-1.5 text-sm">
          {item.priceHidden || !price ? (
            <p>{t("addToCartToSee")}</p>
          ) : (
            <p className="flex flex-wrap items-baseline gap-x-2">
              {(item.offerCount ?? 1) > 1 && <span className="text-ink-muted">{t("sellersFrom", { offerCount: String(item.offerCount ?? "") })}</span>}
              <span className={clsx("font-semibold text-ink", feature ? "text-lg md:text-xl" : "text-base")}>{money(price)}</span>
              {hasStrikePrice(strike, price) && (
                <span className="text-ink-muted">
                  <span className="sr-only">{t("listPrice")}</span>
                  <s>{money(strike)}</s>
                </span>
              )}
            </p>
          )}
          {!item.inStock && <p className="text-warning-700">{t("currentlyUnavailable")}</p>}
          {item.tags && item.tags.length > 0 && (
            <ul className="flex flex-wrap gap-x-2 text-xs text-brand-700" aria-label={t("promotions")}>
              {item.tags.map((tag) => (
                <li key={tag}>{tag}</li>
              ))}
            </ul>
          )}
        </div>
        {mode === "add" && item.lowestOfferId && (
          <CardQuickAdd offerId={item.lowestOfferId} href={href} title={title} price={item.priceHidden ? null : price} compact />
        )}
        {mode === "options" && (
          <Link href={href} aria-label={tq("chooseOptionsLabel", { title })} data-testid="card-choose-options" className="flex-none pb-1.5 text-sm text-brand-700 underline-offset-4 hover:underline">
            {tq("chooseOptions")}
          </Link>
        )}
      </div>
    </article>
  );
}
