import { formatMoney } from "@yuanyuan/api-client";
import Link from "next/link";
import clsx from "clsx";
import type { AssetCard } from "@/lib/buyer-assets";
import { CARD_ASPECT } from "@/lib/card-image";
import { useTranslations, useLocale } from "next-intl";
import type { Translator } from "@/i18n/types";

function price(card: AssetCard, t: Translator<"assets.assetCard">, locale: string): string | null {
  if (card.priceHidden) return t("addToCartToSeePrice");
  if (!card.price?.amount) return null;
  return formatMoney({ amount: card.price.amount, currency: card.price.currency ?? "USD" }, locale);
}

/** 收藏、最近浏览、到货通知共用的商品卡：失效商品标灰（设计“失效商品标灰”），封禁的没有详情页，不给链接。 */
export function AssetCardView({ card }: { card: AssetCard }) {
  const locale = useLocale();
  const t = useTranslations("assets.assetCard");
  const body = (
    <>
      <div className={clsx(CARD_ASPECT, "overflow-hidden rounded-[var(--radius-card)] bg-line")}>
        {card.mainImage && (
          // 图片来自对象存储 / CDN，域名按环境变化，暂不经 next/image 优化
          // eslint-disable-next-line @next/next/no-img-element
          <img
            src={card.mainImage}
            alt={card.title ?? ""}
            loading="lazy"
            decoding="async"
            width={300}
            height={375}
            className="h-full w-full object-cover"
          />
        )}
      </div>
      {card.brandName && <p className="text-sm text-ink-muted">{card.brandName}</p>}
      <h3 className="line-clamp-2 font-medium">{card.title}</h3>
    </>
  );
  const shown = price(card, t, locale);
  return (
    <article className="vs-zoom flex h-full flex-col gap-2" data-available={card.available}>
      <div className={clsx("flex flex-col gap-2", !card.available && "opacity-60 grayscale")}>
        {card.url ? (
          <Link href={card.url} className="flex flex-col gap-2 hover:underline">
            {body}
          </Link>
        ) : (
          body
        )}
      </div>
      {!card.available ? (
        <p className="text-sm font-medium">{t("noLongerAvailable")}</p>
      ) : (
        <div className="text-sm">
          {shown && <p className="font-semibold">{shown}</p>}
          {card.outOfStock && <p className="text-danger-600">{t("outOfStock")}</p>}
        </div>
      )}
    </article>
  );
}
