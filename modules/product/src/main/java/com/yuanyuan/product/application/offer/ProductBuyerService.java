package com.yuanyuan.product.application.offer;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.yuanyuan.product.api.Compliance;
import com.yuanyuan.product.api.NetContent;
import com.yuanyuan.product.api.OfferStatus;
import com.yuanyuan.product.api.ProductBuyerApi;
import com.yuanyuan.product.api.ProductStatus;
import com.yuanyuan.product.api.ProductType;
import com.yuanyuan.product.api.VariantAttr;
import com.yuanyuan.product.api.VariantOption;
import com.yuanyuan.product.application.ProductSupport;
import com.yuanyuan.product.application.catalog.CategoryService;
import com.yuanyuan.product.application.catalog.ProductLibraryService;
import com.yuanyuan.product.infrastructure.catalog.ProductFamilyMapper;
import com.yuanyuan.product.infrastructure.catalog.ProductFamilyRow;
import com.yuanyuan.product.infrastructure.catalog.ProductMapper;
import com.yuanyuan.product.infrastructure.catalog.ProductRow;
import com.yuanyuan.product.infrastructure.offer.OfferMapper;
import com.yuanyuan.product.infrastructure.offer.OfferRow;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.springframework.stereotype.Service;
import tools.jackson.core.type.TypeReference;

/** 买家端读接口：详情（产品 + 在售 offers）、前台类目树、商品卡片。 */
@Service
class ProductBuyerService implements ProductBuyerApi {

    private static final TypeReference<List<VariantAttr>> VARIANTS = new TypeReference<>() {};
    private static final TypeReference<List<String>> STRINGS = new TypeReference<>() {};

    private final ProductMapper products;
    private final ProductFamilyMapper families;
    private final OfferMapper offers;
    private final ProductLibraryService library;
    private final CategoryService catalog;
    private final OfferInternalService internal;
    private final ProductSupport support;

    ProductBuyerService(
            ProductMapper products,
            ProductFamilyMapper families,
            OfferMapper offers,
            ProductLibraryService library,
            CategoryService catalog,
            OfferInternalService internal,
            ProductSupport support) {
        this.products = products;
        this.families = families;
        this.offers = offers;
        this.library = library;
        this.catalog = catalog;
        this.internal = internal;
        this.support = support;
    }

    @Override
    public ProductDetailView getProductDetail(long productId) {
        ProductRow p = library.product(productId);
        ProductFamilyRow f = library.family(p.familyId);
        List<ProductRow> siblings = library.siblings(f.id);
        Set<Long> onSale = productsOnSale(siblings.stream().map(s -> s.id).toList());
        List<OfferBrief> briefs = internal.snapshots(internal.onShelf(p.id)).stream()
                .filter(s -> !s.giftOnly())
                .map(s -> new OfferBrief(
                        s.offerId(),
                        s.sellerId(),
                        s.shopId(),
                        null,
                        s.condition(),
                        s.saleMode(),
                        s.fulfillmentType(),
                        Map.of(),
                        s.handlingDays(),
                        s.returnPolicy(),
                        s.warranty(),
                        s.services(),
                        s.extAttrOptions()))
                .toList();
        String brandName = p.brandId == null
                ? null
                : catalog.brandNames(List.of(p.brandId)).get(p.brandId);
        return new ProductDetailView(
                p.id,
                f.id,
                p.categoryId,
                p.title,
                library.mediaOf(p.id),
                p.mainImage,
                p.brandId,
                brandName,
                p.gtin,
                p.modelNumber,
                ProductType.valueOf(p.productType),
                library.attrDisplays(p),
                support.readList(p.variantAttrs, VARIANTS),
                siblings.stream()
                        .filter(s -> !ProductStatus.BLOCKED.name().equals(s.status))
                        .map(s -> new VariantOption(
                                s.id,
                                s.title,
                                support.readList(s.variantAttrs, VARIANTS),
                                s.slug,
                                ProductStatus.valueOf(s.status),
                                onSale.contains(s.id)))
                        .toList(),
                support.read(p.compliance, Compliance.class),
                library.detailOf(p.id),
                support.readList(p.bulletPoints, STRINGS),
                support.readList(p.inTheBox, STRINGS),
                p.netContent == null ? null : new NetContent(p.netContent, p.netContentUnit, p.unitCount),
                p.slug,
                f.slug,
                OfferInternalService.canonicalUrl(f),
                OfferInternalService.productUrl(f, p.id),
                ProductStatus.valueOf(p.status),
                briefs);
    }

    @Override
    public List<FrontendCategoryNode> getFrontendCategoryTree() {
        return catalog.getFrontendCategoryTree();
    }

    @Override
    public List<ProductCardView> batchGetCards(List<Long> productIds) {
        if (productIds == null || productIds.isEmpty()) {
            return List.of();
        }
        Map<Long, ProductRow> ps =
                products.selectByIds(productIds).stream().collect(Collectors.toMap(p -> p.id, Function.identity()));
        Map<Long, ProductFamilyRow> fs = ps.isEmpty()
                ? Map.of()
                : families
                        .selectByIds(ps.values().stream()
                                .map(p -> p.familyId)
                                .distinct()
                                .toList())
                        .stream()
                        .collect(Collectors.toMap(f -> f.id, Function.identity()));
        Map<Long, String> brands =
                catalog.brandNames(ps.values().stream().map(p -> p.brandId).toList());
        Map<Long, Long> defaultOffer = defaultOffers(List.copyOf(ps.keySet()));
        return productIds.stream()
                .distinct()
                .map(ps::get)
                .filter(Objects::nonNull)
                .map(p -> new ProductCardView(
                        p.id,
                        p.familyId,
                        p.title,
                        p.mainImage,
                        brands.get(p.brandId),
                        fs.containsKey(p.familyId) ? OfferInternalService.productUrl(fs.get(p.familyId), p.id) : null,
                        ProductStatus.valueOf(p.status),
                        defaultOffer.containsKey(p.id),
                        defaultOffer.get(p.id)))
                .toList();
    }

    private Set<Long> productsOnSale(List<Long> productIds) {
        return defaultOffers(productIds).keySet();
    }

    /** 产品 → 第一个在售且非 gift_only 的 offer（一期只有一个商家）。 */
    private Map<Long, Long> defaultOffers(List<Long> productIds) {
        if (productIds.isEmpty()) {
            return Map.of();
        }
        Map<Long, Long> out = new HashMap<>();
        for (OfferRow o : offers.selectList(new QueryWrapper<OfferRow>()
                .select("id", "product_id")
                .in("product_id", productIds)
                .eq("status", OfferStatus.ON_SHELF.name())
                .eq("gift_only", false)
                .orderByAsc("id"))) {
            out.putIfAbsent(o.productId, o.id);
        }
        return out;
    }
}
