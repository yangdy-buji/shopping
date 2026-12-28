package com.yuanyuan.product.application.offer;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.yuanyuan.common.BizException;
import com.yuanyuan.config.api.ExtAudience;
import com.yuanyuan.config.api.ExtDefinitionQueryApi;
import com.yuanyuan.config.api.ExtDefinitionView;
import com.yuanyuan.product.api.Compliance;
import com.yuanyuan.product.api.NetContent;
import com.yuanyuan.product.api.OfferStatus;
import com.yuanyuan.product.api.ProductBuyerApi;
import com.yuanyuan.product.api.ProductError;
import com.yuanyuan.product.api.ProductStatus;
import com.yuanyuan.product.api.ProductType;
import com.yuanyuan.product.api.VariantAttr;
import com.yuanyuan.product.api.VariantOption;
import com.yuanyuan.product.application.ProductSupport;
import com.yuanyuan.product.application.catalog.CategoryService;
import com.yuanyuan.product.application.catalog.FrontendCategoryService;
import com.yuanyuan.product.application.catalog.ProductLibraryService;
import com.yuanyuan.product.domain.offer.ext.ProductDisplayExt;
import com.yuanyuan.product.domain.offer.ext.ProductDisplayExt.OfferDisplay;
import com.yuanyuan.product.infrastructure.catalog.AttributeRow;
import com.yuanyuan.product.infrastructure.catalog.ProductFamilyMapper;
import com.yuanyuan.product.infrastructure.catalog.ProductFamilyRow;
import com.yuanyuan.product.infrastructure.catalog.ProductMapper;
import com.yuanyuan.product.infrastructure.catalog.ProductRow;
import com.yuanyuan.product.infrastructure.offer.OfferMapper;
import com.yuanyuan.product.infrastructure.offer.OfferRow;
import com.yuanyuan.spi.ext.ExtFacts;
import com.yuanyuan.spi.runtime.ext.ExtensionExecutor;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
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
    private static final TypeReference<Map<String, String>> TAGS = new TypeReference<>() {};
    static final String B2B_TAG = "plat.b2b";
    private static final TypeReference<List<Long>> LONGS = new TypeReference<>() {};

    private final ProductMapper products;
    private final ProductFamilyMapper families;
    private final OfferMapper offers;
    private final ProductLibraryService library;
    private final CategoryService catalog;
    private final FrontendCategoryService frontendCategories;
    private final OfferInternalService internal;
    private final ProductSupport support;
    private final ExtensionExecutor extensions;
    private final ExtDefinitionQueryApi definitions;

    ProductBuyerService(
            ProductMapper products,
            ProductFamilyMapper families,
            OfferMapper offers,
            ProductLibraryService library,
            CategoryService catalog,
            FrontendCategoryService frontendCategories,
            OfferInternalService internal,
            ProductSupport support,
            ExtensionExecutor extensions,
            ExtDefinitionQueryApi definitions) {
        this.definitions = definitions;
        this.extensions = extensions;
        this.products = products;
        this.families = families;
        this.offers = offers;
        this.library = library;
        this.catalog = catalog;
        this.frontendCategories = frontendCategories;
        this.internal = internal;
        this.support = support;
    }

    /** ProductDisplayExt：买家端价格与加购的展示开关（详情页、收藏与最近浏览同一判定）；业务身份按 offer 的商家与履约形态推算（平台 SPI 计划 R3）。 */
    private OfferDisplay display(
            long sellerId, com.yuanyuan.common.model.FulfillmentType fulfillmentType, long capFlags) {
        return extensions.reduce(
                ProductDisplayExt.class,
                ExtFacts.forLine(
                        com.yuanyuan.config.api.BizIdentityApi.forExtensions(null, sellerId, fulfillmentType),
                        Map.of(),
                        Map.of(),
                        capFlags,
                        0L,
                        null),
                OfferDisplay.NORMAL,
                ProductDisplayExt::decorate);
    }

    @Override
    public ProductDetailView getProductDetail(long productId) {
        ProductRow p = library.product(productId);
        ProductFamilyRow f = library.family(p.familyId);
        List<ProductRow> siblings = library.siblings(f.id);
        return detail(p, f, siblings, productsOnSale(ids(siblings)), null);
    }

    @Override
    public FamilyDetailView getFamilyDetail(long familyId, Long productId, Set<String> viewerTags) {
        ProductFamilyRow f = library.family(familyId);
        List<ProductRow> all = library.siblings(f.id);
        List<ProductRow> visible = all.stream()
                .filter(s -> !ProductStatus.DRAFT.name().equals(s.status))
                .toList();
        if (visible.isEmpty() || b2bOnly(all)) {
            throw new BizException(ProductError.PRODUCT_FAMILY_NOT_FOUND);
        }
        Map<Long, List<Set<String>>> goodsTags = goodsTags(visible);
        Set<Long> hidden = hidden(goodsTags, viewerTags);
        if (!hidden.isEmpty()) {
            visible = visible.stream().filter(s -> !hidden.contains(s.id)).toList();
            if (visible.isEmpty()) {
                throw new BizException(ProductError.PRODUCT_FAMILY_NOT_FOUND);
            }
        }
        Set<Long> onSale = productsOnSale(ids(visible));
        ProductRow requested = productId == null
                ? null
                : visible.stream()
                        .filter(s -> s.id.equals(productId))
                        .findFirst()
                        .orElse(null);
        ProductRow chosen = requested != null ? requested : defaultVariant(visible, onSale);
        boolean test =
                goodsTags.getOrDefault(chosen.id, List.of()).stream().anyMatch(t -> t.contains(ExtAudience.TEST));
        return new FamilyDetailView(detail(chosen, f, visible, onSale, viewerTags), requested != null, test);
    }

    @Override
    public Set<Long> hiddenProducts(Collection<Long> productIds, Set<String> viewerTags) {
        if (productIds == null || productIds.isEmpty()) {
            return Set.of();
        }
        return hidden(goodsTags(products.selectByIds(Set.copyOf(productIds))), viewerTags);
    }

    /** 每个产品各可售 offer 的生效标签（offer 标 ∪ 产品标）；没有在售 offer 的只有产品标一组。 */
    private Map<Long, List<Set<String>>> goodsTags(Collection<ProductRow> rows) {
        if (rows.isEmpty()) {
            return Map.of();
        }
        Map<Long, List<String>> offerTags = new HashMap<>();
        for (OfferRow o : offers.selectList(new QueryWrapper<OfferRow>()
                .select("id", "product_id", "tags")
                .in("product_id", rows.stream().map(r -> r.id).toList())
                .eq("status", OfferStatus.ON_SHELF.name())
                .eq("gift_only", false))) {
            offerTags.computeIfAbsent(o.productId, k -> new ArrayList<>()).add(o.tags);
        }
        Map<Long, List<Set<String>>> out = new HashMap<>();
        for (ProductRow r : rows) {
            Set<String> own = tagCodes(r.tags);
            List<Set<String>> sets = new ArrayList<>();
            for (String json : offerTags.getOrDefault(r.id, List.of())) {
                Set<String> merged = new HashSet<>(own);
                merged.addAll(tagCodes(json));
                sets.add(merged);
            }
            out.put(r.id, sets.isEmpty() ? List.of(own) : sets);
        }
        return out;
    }

    /** 所有可售 offer 都不对当前用户开放的产品。 */
    private Set<Long> hidden(Map<Long, List<Set<String>>> goodsTags, Set<String> viewerTags) {
        Map<String, ExtDefinitionView> defs = definitions.all();
        return goodsTags.entrySet().stream()
                .filter(e -> e.getValue().stream().noneMatch(t -> ExtAudience.allowed(defs, t, viewerTags)))
                .map(Map.Entry::getKey)
                .collect(Collectors.toSet());
    }

    private Set<String> tagCodes(String json) {
        return json == null ? Set.of() : support.read(json, TAGS).keySet();
    }

    /** 只给 B2B 贸易站用的款：有变体打了 plat.b2b，且款下没有任何 offer（不论状态）。建了 offer 就按零售规则展示（b2b-#4）。 */
    private boolean b2bOnly(List<ProductRow> variants) {
        return variants.stream()
                        .anyMatch(p ->
                                p.tags != null && support.read(p.tags, TAGS).containsKey(B2B_TAG))
                && offers.selectCount(new QueryWrapper<OfferRow>()
                                .in("product_id", ids(variants))
                                .eq("deleted_id", 0))
                        == 0;
    }

    /** 默认变体：有在售 offer 的 ACTIVE → ACTIVE → RETIRED → BLOCKED（同级按 id 升序）。 */
    static ProductRow defaultVariant(List<ProductRow> visible, Set<Long> onSale) {
        return visible.stream()
                .min(Comparator.comparingInt((ProductRow s) -> rank(s, onSale)).thenComparing(s -> s.id))
                .orElseThrow();
    }

    private static int rank(ProductRow s, Set<Long> onSale) {
        if (ProductStatus.ACTIVE.name().equals(s.status)) {
            return onSale.contains(s.id) ? 0 : 1;
        }
        return ProductStatus.RETIRED.name().equals(s.status) ? 2 : 3;
    }

    private static List<Long> ids(List<ProductRow> rows) {
        return rows.stream().map(s -> s.id).toList();
    }

    /**
     * 组装买家商品详情：在售的 offer 摘要（排除只作赠品的，带虚拟商品的购买前条款、退货与保修、可加服务、隐藏价格与禁止加购标记）、
     * 品牌名、图片与属性、销售属性维度、同款式下可选的变体（排除封禁与草稿，标出是否在售）、合规信息、详情与卖点、包装清单、
     * 净含量与规范链接。
     *
     * @param viewerTags 按受众过滤 offer；为空（内部读取）时不过滤
     */
    private ProductDetailView detail(
            ProductRow p, ProductFamilyRow f, List<ProductRow> siblings, Set<Long> onSale, Set<String> viewerTags) {
        List<OfferBrief> briefs = internal.snapshots(internal.onShelf(p.id)).stream()
                .filter(s -> !s.giftOnly())
                .filter(s -> viewerTags == null
                        || s.tags() == null
                        || ExtAudience.allowed(definitions.all(), s.tags().keySet(), viewerTags))
                .map(s -> new OfferBrief(
                        s.offerId(),
                        s.sellerId(),
                        s.shopId(),
                        null,
                        s.condition(),
                        s.saleMode(),
                        s.fulfillmentType(),
                        // 服务券 / 凭证的购买前条款（迭代 5 切片 5A：不可退、查看后不退须购买前醒目展示）
                        com.yuanyuan.fulfillment.api.VirtualConfig.display(s.fulfillmentType(), s.fulfillmentConfig()),
                        s.handlingDays(),
                        s.returnPolicy(),
                        s.warranty(),
                        s.services(),
                        s.extAttrOptions(),
                        display(s.sellerId(), s.fulfillmentType(), s.capFlags()).priceHidden(),
                        display(s.sellerId(), s.fulfillmentType(), s.capFlags()).addToCartDenied(),
                        s.pickupOnly()))
                .toList();
        String brandName = p.brandId == null
                ? null
                : catalog.brandNames(List.of(p.brandId)).get(p.brandId);
        List<Long> dims = support.readList(f.variantAttrIds, LONGS);
        Map<Long, AttributeRow> dimAttrs = catalog.attributesById(dims);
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
                dims.stream()
                        .filter(dimAttrs::containsKey)
                        .map(d -> new VariantDimension(d, dimAttrs.get(d).name))
                        .toList(),
                siblings.stream()
                        .filter(s -> !ProductStatus.BLOCKED.name().equals(s.status)
                                && !ProductStatus.DRAFT.name().equals(s.status))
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
        return frontendCategories.getFrontendCategoryTree();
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
        Map<Long, OfferRow> defaultOffer = defaultOfferRows(List.copyOf(ps.keySet()));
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
                        defaultOffer.containsKey(p.id) ? defaultOffer.get(p.id).id : null,
                        defaultOffer.containsKey(p.id)
                                && defaultOffer.get(p.id).capFlags != null
                                && display(
                                                defaultOffer.get(p.id).sellerId == null
                                                        ? 0L
                                                        : defaultOffer.get(p.id).sellerId,
                                                defaultOffer.get(p.id).fulfillmentType,
                                                defaultOffer.get(p.id).capFlags)
                                        .priceHidden()))
                .toList();
    }

    private Set<Long> productsOnSale(List<Long> productIds) {
        return defaultOfferRows(productIds).keySet();
    }

    /** 产品 → 第一个在售且非 gift_only 的 offer（一期只有一个商家）。 */
    private Map<Long, OfferRow> defaultOfferRows(List<Long> productIds) {
        if (productIds.isEmpty()) {
            return Map.of();
        }
        Map<Long, OfferRow> out = new HashMap<>();
        for (OfferRow o : offers.selectList(new QueryWrapper<OfferRow>()
                .select("id", "product_id", "cap_flags")
                .in("product_id", productIds)
                .eq("status", OfferStatus.ON_SHELF.name())
                .eq("gift_only", false)
                .orderByAsc("id"))) {
            out.putIfAbsent(o.productId, o);
        }
        return out;
    }
}
