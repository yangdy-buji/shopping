package com.yuanyuan.web.buyer.product;

import com.yuanyuan.common.BizException;
import com.yuanyuan.common.Quantity;
import com.yuanyuan.common.model.FulfillmentType;
import com.yuanyuan.common.site.SiteContext;
import com.yuanyuan.fulfillment.api.FulfillmentApi;
import com.yuanyuan.inventory.api.StockQueryApi;
import com.yuanyuan.inventory.api.StockQueryApi.OfferStockView;
import com.yuanyuan.merchant.api.MerchantApi;
import com.yuanyuan.merchant.api.SellerOnboardingApi;
import com.yuanyuan.product.api.AttrDisplay;
import com.yuanyuan.product.api.PriceQueryApi;
import com.yuanyuan.product.api.PriceQueryApi.EffectivePriceQuery;
import com.yuanyuan.product.api.PriceQueryApi.EffectivePriceView;
import com.yuanyuan.product.api.ProductBuyerApi;
import com.yuanyuan.product.api.ProductBuyerApi.FamilyDetailView;
import com.yuanyuan.product.api.ProductBuyerApi.OfferBrief;
import com.yuanyuan.product.api.ProductBuyerApi.ProductDetailView;
import com.yuanyuan.product.api.ProductError;
import com.yuanyuan.product.api.ProductStatus;
import com.yuanyuan.product.api.VariantOption;
import com.yuanyuan.search.api.SearchApi;
import com.yuanyuan.trade.api.CartApi;
import com.yuanyuan.user.api.UserTagApi;
import com.yuanyuan.web.buyer.product.ProductPageView.Attr;
import com.yuanyuan.web.buyer.product.ProductPageView.Dimension;
import com.yuanyuan.web.buyer.product.ProductPageView.Media;
import com.yuanyuan.web.buyer.product.ProductPageView.MoneyView;
import com.yuanyuan.web.buyer.product.ProductPageView.Offer;
import com.yuanyuan.web.buyer.product.ProductPageView.Price;
import com.yuanyuan.web.buyer.product.ProductPageView.Prop65;
import com.yuanyuan.web.buyer.product.ProductPageView.Returns;
import com.yuanyuan.web.buyer.product.ProductPageView.Route;
import com.yuanyuan.web.buyer.product.ProductPageView.SellerInfo;
import com.yuanyuan.web.buyer.product.ProductPageView.Sibling;
import com.yuanyuan.web.buyer.product.ProductPageView.SimilarItem;
import com.yuanyuan.web.buyer.product.ProductPageView.VariantValue;
import com.yuanyuan.web.buyer.product.ProductPageView.Warranty;
import java.time.Clock;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.springframework.stereotype.Component;

/**
 * 详情页组装（ProductBuyerApi 注释：价格、库存、店铺名由 web-buyer 另取）：产品 + 在售 offers（商品）+ 有效价（价格，按请求时刻取价）
 * + 可售（库存）+ 店铺名（商家）。不缓存任何结果，改价、上下架在下一次请求即生效。
 *
 * <p>可售口径与上架前置条件一致（OfferShelfPolicy）：只有实物（PHYSICAL）看库存可售标志，库存结果中没有该 offer 按无货；
 * 券、凭证与服务不看库存。能力位（隐藏价格、不可加购）由商品模块按 cap_flags 判定后给出，这里不读位图。
 */
@Component
class ProductPageAssembler {

    private final ProductBuyerApi products;
    private final PriceQueryApi prices;
    private final StockQueryApi stocks;
    private final MerchantApi merchants;
    private final SearchApi search;
    private final Clock clock;
    private final FulfillmentApi fulfillment;
    private final CartApi cart;
    private final UserTagApi userTags;
    private final SellerOnboardingApi onboarding;

    static final int SIMILAR_LIMIT = 4;

    ProductPageAssembler(
            ProductBuyerApi products,
            PriceQueryApi prices,
            StockQueryApi stocks,
            MerchantApi merchants,
            SearchApi search,
            Clock clock,
            FulfillmentApi fulfillment,
            CartApi cart,
            UserTagApi userTags,
            SellerOnboardingApi onboarding) {
        this.onboarding = onboarding;
        this.userTags = userTags;
        this.fulfillment = fulfillment;
        this.cart = cart;
        this.products = products;
        this.prices = prices;
        this.stocks = stocks;
        this.merchants = merchants;
        this.search = search;
        this.clock = clock;
    }

    /** 路由判定：只读商品，不取价格与库存。userId 未登录为空（限定受众的商品按款不存在处理）。 */
    Route route(long familyId, Long productId, Long userId) {
        FamilyDetailView fd = products.getFamilyDetail(familyId, productId, userTags.activeCodes(userId));
        ProductDetailView d = fd.detail();
        return new Route(
                String.valueOf(d.familyId()),
                d.familySlug(),
                String.valueOf(d.productId()),
                d.status().name(),
                fd.requestedMatched(),
                d.canonicalUrl(),
                d.url(),
                fd.testProduct());
    }

    /** 详情；BLOCKED 抛 PRODUCT_GONE（410），款不存在抛 PRODUCT_FAMILY_NOT_FOUND（404）。 */
    ProductPageView page(long familyId, Long productId, Long userId) {
        FamilyDetailView fd = products.getFamilyDetail(familyId, productId, userTags.activeCodes(userId));
        ProductDetailView d = fd.detail();
        if (d.status() == ProductStatus.BLOCKED) {
            throw new BizException(ProductError.PRODUCT_GONE);
        }
        List<Offer> offers = offers(d.offers());
        // 规格选择器的可售标记：只问在售的兄弟变体，判定与加购相同（#738）
        Map<Long, Boolean> sellable = cart.sellableProducts(
                d.siblings().stream()
                        .filter(VariantOption::onSale)
                        .map(VariantOption::productId)
                        .toList(),
                userId);
        return new ProductPageView(
                String.valueOf(d.productId()),
                String.valueOf(d.familyId()),
                d.title(),
                d.slug(),
                d.familySlug(),
                d.canonicalUrl(),
                d.url(),
                d.status().name(),
                availability(d.status(), offers),
                d.brandName(),
                d.gtin(),
                d.modelNumber(),
                d.productType().name(),
                d.mainImage(),
                d.media().stream()
                        .map(m -> new Media(m.mediaType(), m.url(), m.altText()))
                        .toList(),
                d.attrs().stream().map(ProductPageAssembler::attr).toList(),
                nullToEmpty(d.bulletPoints()),
                nullToEmpty(d.inTheBox()),
                d.detailHtml(),
                Prop65.of(d.compliance()),
                d.variantDimensions().stream()
                        .map(v -> new Dimension(String.valueOf(v.attrId()), v.name()))
                        .toList(),
                d.variantAttrs().stream().map(VariantValue::of).toList(),
                d.siblings().stream()
                        .map(s -> new Sibling(
                                String.valueOf(s.productId()),
                                s.title(),
                                s.variantAttrs().stream().map(VariantValue::of).toList(),
                                d.canonicalUrl() + "?v=" + s.productId(),
                                s.status().name(),
                                s.onSale(),
                                s.onSale() && sellable.getOrDefault(s.productId(), false)))
                        .toList(),
                offers,
                d.status() == ProductStatus.RETIRED ? similar(d.categoryId(), d.familyId()) : List.of(),
                search.categoryTrail(d.categoryId()).stream()
                        .map(c -> new ProductPageView.CategoryCrumb(String.valueOf(c.id()), c.name(), c.slug()))
                        .toList(),
                fd.testProduct());
    }

    /** 停产页同类推荐：同一后台类目下有货的其他款（商品领域页“URL 与 SEO”）。 */
    private List<SimilarItem> similar(long categoryId, long familyId) {
        return search.similarItems(categoryId, familyId, SIMILAR_LIMIT).stream()
                .map(i -> new SimilarItem(
                        String.valueOf(i.productId()),
                        String.valueOf(i.familyId()),
                        i.title(),
                        i.mainImage(),
                        i.brandName(),
                        "/p/" + i.slug() + "-" + i.familyId() + "?v=" + i.productId(),
                        i.priceHidden() ? null : MoneyView.of(i.minPrice()),
                        i.priceHidden() ? null : MoneyView.of(i.minStrikePrice()),
                        i.priceHidden()))
                .toList();
    }

    /** RETIRED → DISCONTINUED；任一 offer 可购买 → IN_STOCK；否则（含全部下架）OUT_OF_STOCK。 */
    static String availability(ProductStatus status, List<Offer> offers) {
        if (status == ProductStatus.RETIRED) {
            return "DISCONTINUED";
        }
        return offers.stream().anyMatch(Offer::purchasable) ? "IN_STOCK" : "OUT_OF_STOCK";
    }

    private List<Offer> offers(List<OfferBrief> briefs) {
        if (briefs.isEmpty()) {
            return List.of();
        }
        List<Long> ids = briefs.stream().map(OfferBrief::offerId).toList();
        Map<Long, EffectivePriceView> priceByOffer = prices
                .getEffectivePrices(new EffectivePriceQuery(
                        ids.stream()
                                .map(id -> new PriceQueryApi.OfferQty(id, Quantity.of(1)))
                                .toList(),
                        clock.instant(),
                        null,
                        "WEB",
                        false))
                .stream()
                .collect(Collectors.toMap(EffectivePriceView::offerId, Function.identity(), (a, b) -> a));
        List<Long> physical = briefs.stream()
                .filter(b -> b.fulfillmentType() == FulfillmentType.PHYSICAL)
                .map(OfferBrief::offerId)
                .toList();
        Map<Long, Boolean> inStock = physical.isEmpty()
                ? Map.of()
                : stocks.batchGetStock(physical).stream()
                        .collect(Collectors.toMap(OfferStockView::offerId, OfferStockView::inStock, (a, b) -> a));
        // 数字凭证：可售 = 凭证池有可用（迭代 5 切片 5A）；服务券不限量
        List<Long> credentials = briefs.stream()
                .filter(b -> b.fulfillmentType() == FulfillmentType.CREDENTIAL)
                .map(OfferBrief::offerId)
                .toList();
        Map<Long, Integer> pool = credentials.isEmpty() ? Map.of() : fulfillment.credentialAvailability(credentials);
        Map<Long, String> shopNames = new HashMap<>();
        Map<Long, Optional<SellerInfo>> sellers = new HashMap<>();
        Map<Long, Boolean> selfOperated = new HashMap<>();
        return briefs.stream()
                .map(b -> {
                    EffectivePriceView p = priceByOffer.get(b.offerId());
                    boolean hasStock =
                            switch (b.fulfillmentType() == null ? FulfillmentType.PHYSICAL : b.fulfillmentType()) {
                                case PHYSICAL -> inStock.getOrDefault(b.offerId(), false);
                                case CREDENTIAL -> pool.getOrDefault(b.offerId(), 0) > 0;
                                case VOUCHER -> true;
                                // 服务 offer 只能挂在主商品下，不能单独购买
                                case SERVICE_APPOINTMENT -> false;
                            };
                    boolean hasPrice = p != null && p.unitPrice().amount().signum() > 0;
                    return new Offer(
                            String.valueOf(b.offerId()),
                            String.valueOf(b.sellerId()),
                            String.valueOf(b.shopId()),
                            shopNames.computeIfAbsent(
                                    b.shopId(), id -> merchants.getShop(id).name()),
                            b.condition() == null ? null : b.condition().name(),
                            b.fulfillmentType(),
                            b.handlingDays(),
                            Returns.of(b.returnPolicy()),
                            Warranty.of(b.warranty()),
                            b.priceHidden(),
                            b.priceHidden() || p == null ? null : price(p),
                            hasStock,
                            hasPrice && hasStock && !b.addToCartDenied(),
                            b.fulfillmentDisplay() == null
                                            || b.fulfillmentDisplay().isEmpty()
                                    ? null
                                    : b.fulfillmentDisplay(),
                            attrChoices(b.extAttrOptions()),
                            b.pickupOnly(),
                            sellers.computeIfAbsent(b.sellerId(), this::sellerInfo)
                                    .orElse(null),
                            selfOperated.computeIfAbsent(b.sellerId(), this::selfOperated));
                })
                .toList();
    }

    private boolean selfOperated(long sellerId) {
        return sellerId == MerchantApi.SELF_SELLER_ID
                || merchants.getSeller(sellerId).selfOperated();
    }

    /** 第三方商家的公示信息。中国站联营的卖家是平台，不公示供货商。 */
    private Optional<SellerInfo> sellerInfo(long sellerId) {
        return sellerId == MerchantApi.SELF_SELLER_ID || (SiteContext.chinaSite() && selfOperated(sellerId))
                ? Optional.empty()
                : onboarding
                        .disclosure(sellerId)
                        .map(d -> SellerInfo.of(
                                d,
                                onboarding
                                        .licenseFile(sellerId)
                                        .map(key -> SellerLicenseController.url(sellerId))
                                        .orElse(null)));
    }

    static List<ProductPageView.AttrChoice> attrChoices(List<com.yuanyuan.product.api.ExtAttrOption> options) {
        if (options == null) {
            return List.of();
        }
        return options.stream()
                .map(o -> new ProductPageView.AttrChoice(
                        o.code(),
                        o.label(),
                        o.required(),
                        o.values().stream()
                                .map(v -> new ProductPageView.AttrChoiceValue(
                                        v,
                                        o.valueLabels() == null
                                                ? v
                                                : o.valueLabels().getOrDefault(v, v)))
                                .toList()))
                .toList();
    }

    static Price price(EffectivePriceView p) {
        boolean strike = p.strikePrice() != null && !"NONE".equals(p.strikeType());
        return new Price(
                MoneyView.of(p.unitPrice()),
                MoneyView.of(p.regularPrice()),
                p.source(),
                strike ? MoneyView.of(p.strikePrice()) : null,
                strike ? p.strikeType() : "NONE",
                "SALE".equals(p.source()) ? p.saleEndsAt() : null,
                String.valueOf(p.priceVersion()));
    }

    private static Attr attr(AttrDisplay a) {
        return new Attr(
                a.code(),
                a.name(),
                a.unit(),
                nullToEmpty(a.values()),
                a.number() == null ? null : a.number().stripTrailingZeros().toPlainString());
    }

    private static <T> List<T> nullToEmpty(List<T> list) {
        return list == null ? List.of() : list;
    }
}
