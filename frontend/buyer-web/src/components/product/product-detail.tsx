import { FavoriteButton } from "@/components/assets/product-asset-buttons";
import { RecentViewTracker } from "@/components/assets/recent-views";
import { TrackEvent } from "@/components/consent/track-event";
import { ClaimableCoupons, PromotionTags } from "@/components/promotion/coupons";
import { BuyBox } from "./buy-box";
import { EstimatedPrice } from "./buy-box-estimates";
import { PriceBlock } from "./price-block";
import { ProductGallery, type GalleryImage } from "./product-gallery";
import { SimilarItems } from "./similar-items";
import { VariantSelector } from "./variant-selector";
import { itemParams } from "@/lib/analytics";
import { primaryOffer, productJsonLd, serializeJsonLd, siteUrl, variantGroups, type ProductPage } from "@/lib/product";
import { aggregateRatingLd, type RatingSummary } from "@/lib/reviews";
import { ProductReviews, RatingBadge } from "@/components/review/product-reviews";

/**
 * 商品详情主体（买家端页面清单 #4，桌面端左图右购买区）：图集、品牌与标题、价格、变体、购买区、要点、包装清单、规格、图文、Prop 65 警示，
 * 评价区（按款汇总，迭代 5 切片 5B），以及 schema.org Product 结构化数据（有评价时带 aggregateRating）。图文 detailHtml 已由商品模块用白名单净化（设计变更 #25）。
 */
export function ProductDetail({ page, ratingSummary }: { page: ProductPage; ratingSummary?: RatingSummary | null }) {
  const offer = primaryOffer(page);
  const title = page.title ?? "";
  const images: GalleryImage[] = [];
  const seen = new Set<string>();
  for (const m of [{ url: page.mainImage, altText: title }, ...(page.media ?? [])]) {
    if (m.url && !seen.has(m.url)) {
      seen.add(m.url);
      images.push({ url: m.url, alt: m.altText ?? title });
    }
  }
  return (
    <article className="space-y-10">
      {offer?.offerId && <TrackEvent event="view_item" params={itemParams(offer.offerId, offer.price?.unitPrice)} />}
      {page.productId && <RecentViewTracker productId={page.productId} />}
      <script
        type="application/ld+json"
        // 已转义 “<”，商家内容不能闭合 script
        dangerouslySetInnerHTML={{ __html: serializeJsonLd(productJsonLd(page, siteUrl(), aggregateRatingLd(ratingSummary))) }}
      />
      <div className="grid gap-8 md:grid-cols-2">
        <ProductGallery images={images} title={title} />
        <div className="space-y-5">
          {page.brandName && <p className="text-sm font-medium text-brand-700">{page.brandName}</p>}
          <h1 className="text-2xl font-semibold">{title}</h1>
          <RatingBadge summary={ratingSummary} />
          {page.status === "RETIRED" && (
            <p role="note" className="rounded border border-warning-700 p-3 text-sm text-warning-700">
              This product has been discontinued.
            </p>
          )}
          <PriceBlock offer={offer} />
          {offer?.offerId && offer.price?.unitPrice && !offer.priceHidden && <EstimatedPrice offerId={offer.offerId} />}
          {offer?.offerId && <PromotionTags offerId={offer.offerId} />}
          <VariantSelector groups={variantGroups(page)} />
          <BuyBox page={page} offer={offer} />
          {page.productId && <FavoriteButton productId={page.productId} returnTo={page.url ?? "/"} />}
          {offer?.offerId && <ClaimableCoupons offerId={offer.offerId} compact />}
          {offer?.offerId && (
            <p className="text-sm">
              <a className="text-ink-muted underline" href={`/report?offerId=${encodeURIComponent(offer.offerId)}`}>
                Report an issue with this item
              </a>
            </p>
          )}
          {(page.bulletPoints ?? []).length > 0 && (
            <section aria-labelledby="about-h" className="space-y-2">
              <h2 id="about-h" className="text-lg font-semibold">
                About this item
              </h2>
              <ul className="list-disc space-y-1 pl-5">
                {page.bulletPoints!.map((b) => (
                  <li key={b}>{b}</li>
                ))}
              </ul>
            </section>
          )}
        </div>
      </div>

      {page.prop65 && (
        <section aria-labelledby="p65-h" className="rounded border border-warning-700 p-4 text-sm">
          <h2 id="p65-h" className="font-semibold text-warning-700">
            California Proposition 65 warning
          </h2>
          <p className="mt-1">
            This product can expose you to chemicals
            {page.prop65.chemicals?.length ? ` including ${page.prop65.chemicals.join(", ")},` : ""} which{" "}
            {prop65Effect(page.prop65.warningType)}. For more information go to www.P65Warnings.ca.gov.
          </p>
        </section>
      )}

      {(page.attrs ?? []).length > 0 && (
        <section aria-labelledby="spec-h" className="space-y-3">
          <h2 id="spec-h" className="text-lg font-semibold">
            Specifications
          </h2>
          <table className="w-full max-w-2xl border-collapse text-sm">
            <tbody>
              {page.modelNumber && (
                <tr className="border-b border-line">
                  <th scope="row" className="w-1/3 py-2 pr-4 text-left font-medium text-ink-muted">
                    Model number
                  </th>
                  <td className="py-2">{page.modelNumber}</td>
                </tr>
              )}
              {page.attrs!.map((a) => (
                <tr key={a.code ?? a.name} className="border-b border-line">
                  <th scope="row" className="w-1/3 py-2 pr-4 text-left font-medium text-ink-muted">
                    {a.name}
                  </th>
                  <td className="py-2">{attrValue(a)}</td>
                </tr>
              ))}
            </tbody>
          </table>
        </section>
      )}

      {(page.inTheBox ?? []).length > 0 && (
        <section aria-labelledby="box-h" className="space-y-2">
          <h2 id="box-h" className="text-lg font-semibold">
            What&apos;s in the box
          </h2>
          <ul className="list-disc pl-5">
            {page.inTheBox!.map((x) => (
              <li key={x}>{x}</li>
            ))}
          </ul>
        </section>
      )}

      {page.detailHtml && (
        <section aria-labelledby="desc-h" className="space-y-3">
          <h2 id="desc-h" className="text-lg font-semibold">
            Product description
          </h2>
          <div
            className="max-w-none space-y-3 [&_img]:h-auto [&_img]:max-w-full"
            data-testid="detail-html"
            dangerouslySetInnerHTML={{ __html: page.detailHtml }}
          />
        </section>
      )}
      {page.familyId && (
        <ProductReviews familyId={page.familyId} productId={page.productId} initialSummary={ratingSummary ?? null} />
      )}
      {page.status === "RETIRED" && <SimilarItems items={page.similar ?? []} />}
    </article>
  );
}

function prop65Effect(type?: string) {
  if (type === "REPRO") return "is known to the State of California to cause birth defects or other reproductive harm";
  if (type === "BOTH")
    return "are known to the State of California to cause cancer and birth defects or other reproductive harm";
  return "is known to the State of California to cause cancer";
}

function attrValue(a: { values?: string[]; number?: string; unit?: string }) {
  const parts = a.values?.length ? a.values.join(", ") : (a.number ?? "");
  return a.unit && a.number && !a.values?.length ? `${parts} ${a.unit}` : parts;
}
