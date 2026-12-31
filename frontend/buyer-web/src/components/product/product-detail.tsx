import clsx from "clsx";
import Link from "next/link";
import { FavoriteButton } from "@/components/assets/product-asset-buttons";
import { RecentViewTracker } from "@/components/assets/recent-views";
import { TrackBrowse } from "@/components/consent/track-browse";
import { TrackEvent } from "@/components/consent/track-event";
import { ClaimableCoupons, PromotionTags } from "@/components/promotion/coupons";
import { BuyBox } from "./buy-box";
import { EstimatedPrice } from "./buy-box-estimates";
import { PriceBlock } from "./price-block";
import { ProductGallery, type GalleryImage } from "./product-gallery";
import { SellerInfoCard } from "./seller-info";
import { SimilarItems } from "./similar-items";
import { VariantSelector } from "./variant-selector";
import { breadcrumbJsonLd, JsonLd } from "@/components/seo/json-ld";
import { itemParams } from "@/lib/analytics";
import { categoryHref } from "@/lib/catalog";
import { primaryOffer, productJsonLd, serializeJsonLd, siteUrl, variantGroups, type ProductPage } from "@/lib/product";
import { aggregateRatingLd, type RatingSummary } from "@/lib/reviews";
import { imageVariantBases, rewriteDetailImages } from "@/lib/image-variant";
import { freeShippingText, type StoreFreeShipping } from "@/lib/site";
import { ProductReviews, RatingBadge } from "@/components/review/product-reviews";
import { useTranslations } from "next-intl";

const CARD = "space-y-3 rounded-[var(--radius-card)] bg-surface p-6 md:p-7";
const CARD_TITLE = "font-display text-xl font-extrabold";

/**
 * 商品详情主体（买家端页面清单 #4；VS Mall 改版 #629：左图右白色购买卡片，下方信息卡片）：图集、品牌与标题、价格、变体、购买区、
 * 要点 / 规格 / 配送与退货三张卡片、包装清单、图文、Prop 65 警示，评价区（按款汇总，迭代 5 切片 5B），
 * 以及 schema.org Product 结构化数据（有评价时带 aggregateRating）。图文 detailHtml 已由商品模块用白名单净化（设计变更 #25）。
 */
export function ProductDetail({
  page,
  ratingSummary,
  freeShipping = null,
  taxInclusive = false,
  china = false,
  servicePhone,
}: {
  page: ProductPage;
  ratingSummary?: RatingSummary | null;
  /** 全店满额包邮（变更 iteration-5 #625）；没有生效活动时为 null。 */
  freeShipping?: StoreFreeShipping | null;
  /** 价内含税站点（中国站 cn-#37、C5-2b）：价格区写“价格已含税”。 */
  taxInclusive?: boolean;
  /** 中国站：不显示“发货地”（cn-#109）；主图框正方形、第一张信息卡片放到图集下面，左右两栏底部对齐（cn-#110）。 */
  china?: boolean;
  /** 站点客服电话：第三方商家卡片里作为电话举报入口（iteration-5 #1069）。 */
  servicePhone?: string;
}) {
  const t = useTranslations("product.productDetail");
  const ts = useTranslations("lib.site");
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
  const physical = offer?.fulfillmentType === "PHYSICAL";
  const returns = offer?.returnPolicy;
  const hasBullets = (page.bulletPoints ?? []).length > 0;
  const hasSpecs = (page.attrs ?? []).length > 0;
  const crumbs = (page.breadcrumbs ?? []).filter((c) => c.id && c.name);
  // 信息卡片：要点、规格、配送与退货，没有数据的不出
  const cards: React.ReactElement[] = [];
  if (hasBullets) {
    cards.push(
      <section key="about" aria-labelledby="about-h" className={CARD}>
        <h2 id="about-h" className={CARD_TITLE}>{t("aboutThisItem")}</h2>
        <ul className="list-disc space-y-1.5 pl-5 text-[15px] leading-relaxed text-ink-muted">
          {page.bulletPoints!.map((b) => (
            <li key={b}>{b}</li>
          ))}
        </ul>
      </section>,
    );
  }
  if (hasSpecs) {
    cards.push(
      <section key="spec" aria-labelledby="spec-h" className={CARD}>
        <h2 id="spec-h" className={CARD_TITLE}>{t("specifications")}</h2>
        <table className="w-full border-collapse text-sm">
          <tbody>
            {page.modelNumber && (
              <tr className="border-b border-line">
                <th scope="row" className="w-2/5 py-2 pr-4 text-left font-medium text-ink-muted">{t("modelNumber")}</th>
                <td className="py-2">{page.modelNumber}</td>
              </tr>
            )}
            {page.attrs!.map((a) => (
              <tr key={a.code ?? a.name} className="border-b border-line last:border-0">
                <th scope="row" className="w-2/5 py-2 pr-4 text-left font-medium text-ink-muted">
                  {a.name}
                </th>
                <td className="py-2">{attrValue(a)}</td>
              </tr>
            ))}
          </tbody>
        </table>
      </section>,
    );
  }
  if (physical) {
    cards.push(
      <section key="ship" aria-labelledby="ship-h" className={CARD}>
        <h2 id="ship-h" className={CARD_TITLE}>{t("shippingAndReturns")}</h2>
        <p className="text-[15px] leading-relaxed text-ink-muted">
          {offer?.pickupOnly ? t("pickupOnlyNote") : `${freeShipping ? `${freeShippingText(freeShipping, ts)}. ` : ""}${t("shippingCostAtCheckout")}`}{" "}
          {returns?.returnable ? t("returnsWithin", { days: String(returns.returnDays) }) : returns?.qualityHours ? t("freshReturnNote", { hours: String(returns.qualityHours) }) : returns?.exemptReason ? t("exemptReturnNote", { reason: t(`exemptReasons.${returns.exemptReason}`) }) : returns ? t("notReturnableNote") : ""}
        </p>
        <p className="text-sm">
          {/* 帮助中心始终可用（政策页受 site.legal-pages 开关控制，这里不直链） */}
          <Link href="/help" className="font-semibold text-brand-600 hover:underline">{t("shippingHelp")}</Link>
        </p>
      </section>,
    );
  }
  const besideBuyCard = china ? cards.shift() : undefined;
  return (
    <div className="space-y-4">
      {crumbs.length > 0 && (
        <>
          <JsonLd data={breadcrumbJsonLd(crumbs.map((c) => ({ name: c.name, path: categoryHref({ id: c.id!, slug: c.slug }) })))} />
          <nav aria-label={t("breadcrumb")} data-testid="product-breadcrumb">
            <ol className="flex flex-wrap gap-2 text-sm text-ink-muted">
              <li>
                <Link href="/" className="hover:underline">{t("home")}</Link>
              </li>
              {crumbs.map((c) => (
                <li key={c.id}>
                  <span aria-hidden="true">/ </span>
                  <Link href={categoryHref({ id: c.id!, slug: c.slug })} className="hover:underline">
                    {c.name}
                  </Link>
                </li>
              ))}
            </ol>
          </nav>
        </>
      )}
    <article className="space-y-12 md:space-y-14">
      {/* 测试商品不计入浏览统计（变更 iteration-5 #1056） */}
      {!page.testProduct && offer?.offerId && <TrackEvent event="view_item" params={itemParams(offer.offerId, offer.price?.unitPrice)} />}
      {/* PostHog 浏览事件（平台 SPI K2）：只用内部 id、价格、是否有货、履约方式，不带标题 */}
      {!page.testProduct && page.productId && <TrackBrowse event="product_viewed" props={browseProps(page.productId, offer)} />}
      {!page.testProduct && page.productId && offer && offer.inStock === false && (
        <TrackBrowse event="out_of_stock_viewed" props={{ product_id: page.productId }} />
      )}
      {page.productId && <RecentViewTracker productId={page.productId} />}
      <script
        type="application/ld+json"
        // 已转义 “<”，商家内容不能闭合 script
        dangerouslySetInnerHTML={{ __html: serializeJsonLd(productJsonLd(page, siteUrl(), aggregateRatingLd(ratingSummary))) }}
      />
      {/* 中国站：手机上依次是图集、购买卡片、第一张信息卡片；电脑上信息卡片在图集下面，右侧购买卡片占两行，两栏等高 */}
      <div className={china ? "grid gap-6 lg:grid-cols-[minmax(0,1.18fr)_minmax(0,1fr)] lg:grid-rows-[auto_1fr] lg:gap-x-10" : "flex flex-wrap items-start gap-8 lg:gap-10"}>
        <div className={china ? "min-w-0" : "min-w-0 flex-[1_1_480px]"}>
          <ProductGallery images={images} title={title} square={china} />
        </div>
        <div className={china ? "min-w-0 lg:col-start-2 lg:row-span-2 lg:row-start-1" : "min-w-0 flex-[1_1_380px] lg:sticky lg:top-4"}>
          <div className={clsx(china && "h-full", "space-y-5 rounded-[var(--radius-panel)] bg-surface p-6 shadow-[0_8px_32px_rgba(58,42,34,0.08)] md:p-8")} data-testid="buy-card">
            <div className="space-y-2">
              {page.brandName && <p className="text-[13px] font-bold uppercase tracking-[0.8px] text-brand-700">{page.brandName}</p>}
              <h1 className="font-display text-[26px] font-extrabold leading-tight tracking-[-0.6px] md:text-[32px]">{title}</h1>
              <RatingBadge summary={ratingSummary} />
            </div>
            {page.testProduct && (
              <p role="note" className="rounded-[var(--radius-control)] border border-warning-700 p-3 text-sm text-warning-700">{t("testProduct")}</p>
            )}
            {page.status === "RETIRED" && (
              <p role="note" className="rounded-[var(--radius-control)] border border-warning-700 p-3 text-sm text-warning-700">{t("thisProductHasBeenDiscontinued")}</p>
            )}
            <PriceBlock offer={offer} taxInclusive={taxInclusive} />
            {/* 全店包邮不在价格下单独再提示：促销标签与购买区保障清单已有（验收跟进，避免同屏重复） */}
            {offer?.offerId && offer.price?.unitPrice && !offer.priceHidden && <EstimatedPrice offerId={offer.offerId} />}
            {offer?.offerId && <PromotionTags offerId={offer.offerId} />}
            <VariantSelector groups={variantGroups(page)} />
            <BuyBox page={page} offer={offer} freeShipping={freeShipping} showShipsFrom={!china} />
            {page.productId && <FavoriteButton productId={page.productId} returnTo={page.url ?? "/"} />}
            {offer?.offerId && <ClaimableCoupons offerId={offer.offerId} compact />}
            {offer?.offerId && (
              <p className="text-sm">
                <a className="text-ink-muted underline hover:text-brand-700" href={`/report?offerId=${encodeURIComponent(offer.offerId)}`}>{t("reportAnIssueWithThis")}</a>
              </p>
            )}
          </div>
        </div>
        {besideBuyCard && <div className="grid min-w-0" data-testid="info-beside-buy-card">{besideBuyCard}</div>}
      </div>

      {cards.length > 0 && <div className="grid gap-6 md:grid-flow-col md:auto-cols-fr">{cards}</div>}

      {offer?.seller && <SellerInfoCard seller={offer.seller} offerId={offer.offerId} servicePhone={servicePhone} className={CARD} titleClassName={CARD_TITLE} />}

      {page.prop65 && (
        <section aria-labelledby="p65-h" className="rounded-[var(--radius-card)] border border-warning-700 bg-surface p-5 text-sm">
          <h2 id="p65-h" className="font-semibold text-warning-700">{t("californiaProposition65Warning")}</h2>
          <p className="mt-1">
            {t("prop65Warning", {
              including: page.prop65.chemicals?.length ? t("prop65Including", { chemicals: page.prop65.chemicals.join(", ") }) : "",
              effect: t(`prop65Effect.${page.prop65.warningType === "REPRO" || page.prop65.warningType === "BOTH" ? page.prop65.warningType : "CANCER"}`),
            })}
          </p>
        </section>
      )}

      {(page.inTheBox ?? []).length > 0 && (
        <section aria-labelledby="box-h" className={CARD}>
          <h2 id="box-h" className={CARD_TITLE}>{t("whatsInTheBox")}</h2>
          <ul className="list-disc pl-5 text-[15px] text-ink-muted">
            {page.inTheBox!.map((x) => (
              <li key={x}>{x}</li>
            ))}
          </ul>
        </section>
      )}

      {page.detailHtml && (
        <section aria-labelledby="desc-h" className={CARD}>
          <h2 id="desc-h" className={CARD_TITLE}>{t("productDescription")}</h2>
          <div
            className="max-w-none space-y-3 text-[15px] leading-relaxed [&_img]:h-auto [&_img]:max-w-full [&_img]:rounded-[var(--radius-control)]"
            data-testid="detail-html"
            dangerouslySetInnerHTML={{ __html: rewriteDetailImages(page.detailHtml, imageVariantBases()) }}
          />
        </section>
      )}
      {page.familyId && (
        <ProductReviews familyId={page.familyId} productId={page.productId} initialSummary={ratingSummary ?? null} />
      )}
      {page.status === "RETIRED" && <SimilarItems items={page.similar ?? []} />}
    </article>
    </div>
  );
}


function attrValue(a: { values?: string[]; number?: string; unit?: string }) {
  const parts = a.values?.length ? a.values.join(", ") : (a.number ?? "");
  return a.unit && a.number && !a.values?.length ? `${parts} ${a.unit}` : parts;
}

/** product_viewed 的属性（PostHog，平台 SPI K2）。详情页数据里没有类目 id，category_id 暂不带。 */
function browseProps(productId: string, offer: ReturnType<typeof primaryOffer>) {
  return {
    product_id: productId,
    price: offer?.priceHidden ? undefined : offer?.price?.unitPrice?.amount,
    in_stock: typeof offer?.inStock === "boolean" ? offer.inStock : undefined,
    fulfillment_type: offer?.fulfillmentType?.toLowerCase(),
  };
}
