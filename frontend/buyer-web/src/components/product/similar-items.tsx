import clsx from "clsx";
import { CARD_ASPECT } from "@/lib/card-image";
import { formatMoney } from "@yuanyuan/api-client";
import Link from "next/link";
import type { ProductPage } from "@/lib/product";
import { useTranslations } from "next-intl";
import { DEFAULT_LOCALE } from "@/i18n/config";

type SimilarItem = NonNullable<ProductPage["similar"]>[number];

/**
 * 停产详情页的同类推荐（商品领域页“URL 与 SEO”：RETIRED 显示“已停产”与同类推荐）。数据由后端从搜索取同一后台类目下有货的其他款，
 * 价格与列表同口径；隐藏价格的款显示“加入购物车查看价格”。搜索不可用时后端返回空，本区块不渲染。
 */
export function SimilarItems({ items }: { items: SimilarItem[] }) {
  const t = useTranslations("product.similarItems");
  if (items.length === 0) return null;
  return (
    <section aria-labelledby="similar-h" className="space-y-6">
      <h2 id="similar-h" className="font-display text-[22px] font-extrabold tracking-tight md:text-[28px]">{t("similarItems")}</h2>
      <ul className="grid grid-cols-2 gap-x-4 gap-y-8 md:grid-cols-4 md:gap-x-6">
        {items.map((i) => (
          <li key={i.productId} className="vs-zoom">
            <Link href={i.url ?? "#"} prefetch={false} className="flex flex-col gap-2">
              <div className={clsx(CARD_ASPECT, "overflow-hidden rounded-[var(--radius-card)] bg-line")}>
                {i.mainImage && (
                  // 图片来自对象存储 / CDN，暂不经 next/image 优化（设计变更 #95）
                  // eslint-disable-next-line @next/next/no-img-element
                  <img src={i.mainImage} alt={i.title ?? ""} loading="lazy" className="h-full w-full object-cover" />
                )}
              </div>
              {i.brandName && <span className="text-xs text-ink-muted">{i.brandName}</span>}
              <span className="text-base font-medium">{i.title}</span>
              <span className="text-lg font-bold">
                {i.priceHidden || !i.minPrice
                  ? t("seePriceInCart")
                  : formatMoney({ amount: i.minPrice.amount ?? "0", currency: i.minPrice.currency ?? t("uSD") }, DEFAULT_LOCALE)}
              </span>
            </Link>
          </li>
        ))}
      </ul>
    </section>
  );
}
