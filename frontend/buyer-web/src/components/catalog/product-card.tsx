import { formatMoney as format, type Money } from "@yuanyuan/api-client";
import Link from "next/link";
import { productHref, type ItemCard, type MoneyDto } from "@/lib/catalog";
import { useTranslations } from "next-intl";

function formatMoney(m: MoneyDto): string {
  return format({ amount: m.amount ?? "0", currency: m.currency ?? "USD" } satisfies Money);
}

/**
 * 列表商品卡（代表变体）：只展示索引价格与划线价（价格模型判定有效时才有）；隐藏价格的商品显示“加入购物车查看价格”；
 * 同款多规格显示“N options”；多商家时显示“N sellers, from $X”（一期自营只显示价格）。
 */
export function ProductCard({ item, priority = false }: { item: ItemCard; priority?: boolean }) {
  const tr = useTranslations("catalog.productCard");
  const price = item.minPrice;
  const strike = item.minStrikePrice;
  return (
    <article className="flex flex-col rounded-lg border border-line p-3">
      <Link href={productHref(item)} className="group flex flex-1 flex-col gap-2">
        <div className="aspect-square overflow-hidden rounded bg-surface-muted">
          {item.mainImage && (
            // 图片来自对象存储 / CDN，域名按环境变化，暂不经 next/image 优化
            // eslint-disable-next-line @next/next/no-img-element
            <img
              src={item.mainImage}
              alt={item.title ?? ""}
              loading={priority ? "eager" : "lazy"}
              fetchPriority={priority ? "high" : "auto"}
              decoding="async"
              width={600}
              height={600}
              className="h-full w-full object-contain"
            />
          )}
        </div>
        {item.brandName && <p className="text-sm text-ink-muted">{item.brandName}</p>}
        <h3 className="line-clamp-2 font-medium group-hover:underline">{item.title}</h3>
      </Link>
      <div className="mt-2 space-y-1 text-sm">
        {item.priceHidden || !price ? (
          <p className="font-medium">{tr("addToCartToSee")}</p>
        ) : (
          <p>
            {(item.offerCount ?? 1) > 1 && <span className="text-ink-muted">{tr("sellersFrom", { offerCount: String(item.offerCount ?? "") })}</span>}
            <span className="text-lg font-semibold">{formatMoney(price)}</span>
            {strike && strike.amount !== price.amount && (
              <span className="ml-2 text-ink-muted">
                <span className="sr-only">{tr("listPrice")}</span>
                <s>{formatMoney(strike)}</s>
              </span>
            )}
          </p>
        )}
        {(item.variantCount ?? 1) > 1 && <p className="text-ink-muted">{tr("options", { variantCount: String(item.variantCount ?? "") })}</p>}
        {!item.inStock && <p className="text-warning-700">{tr("currentlyUnavailable")}</p>}
        {item.tags && item.tags.length > 0 && (
          <ul className="flex flex-wrap gap-1" aria-label={tr("promotions")}>
            {item.tags.map((t) => (
              <li key={t} className="rounded bg-surface-muted px-2 py-0.5 text-xs">
                {t}
              </li>
            ))}
          </ul>
        )}
      </div>
    </article>
  );
}

export function ProductGrid({ items, label }: { items: ItemCard[]; label: string }) {
  return (
    <ul aria-label={label} className="grid grid-cols-2 gap-4 md:grid-cols-3 lg:grid-cols-4">
      {items.map((item, i) => (
        <li key={item.productId}>
          <ProductCard item={item} priority={i < 4} />
        </li>
      ))}
    </ul>
  );
}
