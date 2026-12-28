package com.yuanyuan.product.application.offer;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.yuanyuan.common.BizException;
import com.yuanyuan.common.CommonError;
import com.yuanyuan.common.CursorPage;
import com.yuanyuan.common.i18n.MessageText;
import com.yuanyuan.common.model.DeliveryBy;
import com.yuanyuan.common.model.FulfillmentType;
import com.yuanyuan.common.site.SiteContext;
import com.yuanyuan.config.api.ExtDefinitionQueryApi;
import com.yuanyuan.config.api.ExtDefinitionView;
import com.yuanyuan.product.api.BillingMode;
import com.yuanyuan.product.api.Compliance;
import com.yuanyuan.product.api.EntityTagApi.AttrOptionInput;
import com.yuanyuan.product.api.ExtAttrOption;
import com.yuanyuan.product.api.ItemCondition;
import com.yuanyuan.product.api.OfferInternalApi;
import com.yuanyuan.product.api.OfferServiceView;
import com.yuanyuan.product.api.OfferStatus;
import com.yuanyuan.product.api.ProductError;
import com.yuanyuan.product.api.ProductStatus;
import com.yuanyuan.product.api.ProductType;
import com.yuanyuan.product.api.ReturnPolicy;
import com.yuanyuan.product.api.SaleMode;
import com.yuanyuan.product.api.ServiceSpec;
import com.yuanyuan.product.api.ShipRestriction;
import com.yuanyuan.product.api.VariantAttr;
import com.yuanyuan.product.api.WarrantyView;
import com.yuanyuan.product.application.ProductSupport;
import com.yuanyuan.product.application.catalog.CategoryService;
import com.yuanyuan.product.application.catalog.FrontendCategoryService;
import com.yuanyuan.product.application.catalog.ProductLibraryService;
import com.yuanyuan.product.domain.offer.TagMaterializer;
import com.yuanyuan.product.infrastructure.catalog.CategoryMapper;
import com.yuanyuan.product.infrastructure.catalog.CategoryRow;
import com.yuanyuan.product.infrastructure.catalog.ProductFamilyRow;
import com.yuanyuan.product.infrastructure.catalog.ProductMapper;
import com.yuanyuan.product.infrastructure.catalog.ProductRow;
import com.yuanyuan.product.infrastructure.offer.OfferMapper;
import com.yuanyuan.product.infrastructure.offer.OfferRow;
import com.yuanyuan.product.infrastructure.offer.OfferServiceMapper;
import com.yuanyuan.product.infrastructure.offer.OfferServiceRow;
import com.yuanyuan.product.infrastructure.offer.WarrantyTermsMapper;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.springframework.stereotype.Service;
import tools.jackson.core.type.TypeReference;

/** 内部调用：下单快照（交易、售后、履约、营销）与搜索索引回查。 */
@Service
public class OfferInternalService implements OfferInternalApi {

    private static final int MAX_BATCH = 200;
    private static final TypeReference<List<VariantAttr>> VARIANTS = new TypeReference<>() {};
    private static final TypeReference<List<String>> STRINGS = new TypeReference<>() {};
    private static final TypeReference<Map<String, Object>> MAP = new TypeReference<>() {};
    private static final TypeReference<Map<String, String>> STRING_MAP = new TypeReference<>() {};
    private static final TypeReference<List<AttrOptionInput>> ATTR_OPTIONS = new TypeReference<>() {};

    private final ExtDefinitionQueryApi extDefinitions;
    private final com.yuanyuan.product.application.listing.ComplianceRuleBook ruleBook;
    private final OfferMapper offers;
    private final ProductMapper products;
    private final CategoryMapper categories;
    private final WarrantyTermsMapper warranties;
    private final ProductLibraryService library;
    private final CategoryService catalog;
    private final FrontendCategoryService frontendCategories;
    private final ProductSupport support;
    private final OfferServiceMapper offerServices;

    private final com.yuanyuan.product.infrastructure.price.OfferDailySalesMapper dailySales;

    OfferInternalService(
            OfferMapper offers,
            ProductMapper products,
            CategoryMapper categories,
            WarrantyTermsMapper warranties,
            ProductLibraryService library,
            CategoryService catalog,
            FrontendCategoryService frontendCategories,
            ProductSupport support,
            OfferServiceMapper offerServices,
            com.yuanyuan.product.infrastructure.price.OfferDailySalesMapper dailySales,
            ExtDefinitionQueryApi extDefinitions,
            com.yuanyuan.product.application.listing.ComplianceRuleBook ruleBook) {
        this.ruleBook = ruleBook;
        this.extDefinitions = extDefinitions;
        this.dailySales = dailySales;
        this.offerServices = offerServices;
        this.offers = offers;
        this.products = products;
        this.categories = categories;
        this.warranties = warranties;
        this.library = library;
        this.catalog = catalog;
        this.frontendCategories = frontendCategories;
        this.support = support;
    }

    @Override
    public Map<Long, Long> recentUnitsSold(java.util.Collection<Long> offerIds, int days) {
        if (offerIds == null || offerIds.isEmpty()) {
            return Map.of();
        }
        java.time.LocalDate since =
                java.time.LocalDate.now(SiteContext.businessZone()).minusDays(days);
        Map<Long, Long> out = new java.util.HashMap<>();
        for (var r : dailySales.recent(offerIds, since)) {
            out.put(r.offerId, r.units == null ? 0L : r.units.longValue());
        }
        return out;
    }

    @Override
    public List<OfferSnapshotView> batchGetOfferSnapshot(List<Long> offerIds) {
        if (offerIds == null || offerIds.isEmpty()) {
            return List.of();
        }
        if (offerIds.size() > MAX_BATCH) {
            throw new BizException(
                    CommonError.COMMON_INVALID_ARGUMENT,
                    MessageText.variant(CommonError.COMMON_INVALID_ARGUMENT, "product.offerBatchLimit"));
        }
        Map<Long, OfferRow> byId =
                offers.selectByIds(offerIds).stream().collect(Collectors.toMap(o -> o.id, Function.identity()));
        List<OfferRow> ordered = offerIds.stream()
                .distinct()
                .map(byId::get)
                .filter(o -> o != null && o.productId != null)
                .toList();
        return snapshots(ordered);
    }

    @Override
    public List<OfferSnapshotView> listOnShelfOffersByProduct(long productId) {
        return snapshots(onShelf(productId));
    }

    List<OfferRow> onShelf(long productId) {
        return offers.selectList(new QueryWrapper<OfferRow>()
                .eq("product_id", productId)
                .eq("status", OfferStatus.ON_SHELF.name())
                .orderByAsc("id"));
    }

    /** 主商品的搭配服务：只给在售的服务 offer（下架的服务不再可选）；一次批量取齐。 */
    private Map<Long, List<OfferServiceView>> services(List<OfferRow> rows) {
        List<Long> ids = rows.stream().map(o -> o.id).toList();
        List<OfferServiceRow> bindings = offerServices.selectList(
                new QueryWrapper<OfferServiceRow>().in("offer_id", ids).orderByAsc("sort_order", "id"));
        if (bindings.isEmpty()) {
            return Map.of();
        }
        Map<Long, OfferRow> svcOffers =
                offers
                        .selectByIds(bindings.stream()
                                .map(b -> b.serviceOfferId)
                                .distinct()
                                .toList())
                        .stream()
                        .filter(o -> OfferStatus.ON_SHELF.name().equals(o.status) && o.productId != null)
                        .collect(Collectors.toMap(o -> o.id, Function.identity()));
        if (svcOffers.isEmpty()) {
            return Map.of();
        }
        Map<Long, ProductRow> svcProducts =
                products
                        .selectByIds(svcOffers.values().stream()
                                .map(o -> o.productId)
                                .distinct()
                                .toList())
                        .stream()
                        .collect(Collectors.toMap(p -> p.id, Function.identity()));
        Map<Long, List<OfferServiceView>> out = new java.util.HashMap<>();
        for (OfferServiceRow b : bindings) {
            OfferRow so = svcOffers.get(b.serviceOfferId);
            ProductRow sp = so == null ? null : svcProducts.get(so.productId);
            ServiceSpec spec = sp == null ? null : support.read(sp.serviceSpec, ServiceSpec.class);
            if (spec == null || spec.kind() == null) {
                continue;
            }
            boolean included = "INCLUDED".equals(b.binding);
            out.computeIfAbsent(b.offerId, k -> new java.util.ArrayList<>())
                    .add(new OfferServiceView(
                            so.id,
                            sp.id,
                            spec.kind(),
                            b.binding,
                            included,
                            sp.title,
                            b.exclusiveGroup,
                            Boolean.TRUE.equals(b.requiresOnSite),
                            spec.requiredLicenses() == null ? java.util.Set.of() : spec.requiredLicenses(),
                            spec.completedServiceRefund() == null ? "SELLER_FAULT" : spec.completedServiceRefund(),
                            spec.includes() == null ? List.of() : spec.includes(),
                            spec.excludes() == null ? List.of() : spec.excludes()));
        }
        return out;
    }

    /** 批量组装快照：产品、类目（税码与配送限制的默认值）、保修条款一次取齐。 */
    public List<OfferSnapshotView> snapshots(List<OfferRow> rows) {
        if (rows.isEmpty()) {
            return List.of();
        }
        Map<Long, ProductRow> ps =
                products
                        .selectByIds(
                                rows.stream().map(o -> o.productId).distinct().toList())
                        .stream()
                        .collect(Collectors.toMap(p -> p.id, Function.identity()));
        Map<Long, CategoryRow> cs =
                categories
                        .selectByIds(ps.values().stream()
                                .map(p -> p.categoryId)
                                .distinct()
                                .toList())
                        .stream()
                        .collect(Collectors.toMap(c -> c.id, Function.identity()));
        List<Long> warrantyIds = rows.stream()
                .map(o -> o.warrantyTermsId)
                .filter(Objects::nonNull)
                .distinct()
                .toList();
        Map<Long, WarrantyView> ws = warrantyIds.isEmpty()
                ? Map.of()
                : warranties.selectByIds(warrantyIds).stream()
                        .collect(Collectors.toMap(w -> w.id, OfferService::warrantyView));
        Map<Long, List<OfferServiceView>> services = services(rows);
        return rows.stream()
                .filter(o -> ps.containsKey(o.productId))
                .map(o -> snapshot(
                        o,
                        ps.get(o.productId),
                        cs.get(ps.get(o.productId).categoryId),
                        o.warrantyTermsId == null ? null : ws.get(o.warrantyTermsId),
                        services.getOrDefault(o.id, List.of())))
                .toList();
    }

    private Map<String, String> stringMap(String json) {
        return json == null || json.isBlank() ? Map.of() : support.read(json, STRING_MAP);
    }

    /** 买家可选属性：offer 级优先，否则 product 级；定义已不可写的不再给买家选。 */
    private List<ExtAttrOption> attrOptions(OfferRow o, ProductRow p) {
        String json = o.extAttrs != null && !o.extAttrs.isBlank() ? o.extAttrs : p.extAttrs;
        if (json == null || json.isBlank()) {
            return List.of();
        }
        Map<String, ExtDefinitionView> defs = extDefinitions.all();
        return support.readList(json, ATTR_OPTIONS).stream()
                .filter(in -> defs.containsKey(in.code()) && defs.get(in.code()).writable())
                .map(in -> {
                    ExtDefinitionView d = defs.get(in.code());
                    Map<String, String> labels = new java.util.LinkedHashMap<>();
                    in.values().forEach(v -> labels.put(v, d.label(v)));
                    return new ExtAttrOption(
                            d.code(), ExtAttrOption.defaultLabel(d.code()), in.values(), in.required(), labels);
                })
                .toList();
    }

    /** 生效标签中传到购物车或订单行的属性（ATTRIBUTE）。 */
    private Map<String, String> propagatedAttrs(Map<String, Object> tags) {
        if (tags.isEmpty()) {
            return Map.of();
        }
        Map<String, ExtDefinitionView> defs = extDefinitions.all();
        Map<String, String> out = new java.util.LinkedHashMap<>();
        tags.forEach((code, value) -> {
            ExtDefinitionView d = defs.get(code);
            if (d != null
                    && "ATTRIBUTE".equals(d.kind())
                    && (d.propagatesTo("CART_ITEM") || d.propagatesTo("ORDER_ITEM"))) {
                out.put(code, String.valueOf(value));
            }
        });
        return out;
    }

    private OfferSnapshotView snapshot(
            OfferRow o, ProductRow p, CategoryRow c, WarrantyView warranty, List<OfferServiceView> services) {
        SaleMode saleMode = SaleMode.valueOf(o.saleMode);
        ShipRestriction ship = support.read(p.shipRestriction, ShipRestriction.class);
        if (ship == null && c != null) {
            // 规则库的类目配送限制默认值优先于类目自身的默认（iteration-5 #370）
            ship = ruleBook.current()
                    .shipDefault(c.path)
                    .orElseGet(() -> support.read(c.shipRestriction, ShipRestriction.class));
        }
        List<DeliveryBy> deliveryModes =
                o.deliveryModes == null ? List.of() : support.readDeliveryModes(o.deliveryModes);
        if (deliveryModes.isEmpty() && o.fulfillmentType == FulfillmentType.PHYSICAL) {
            // 为空按商家默认：自营为平台配送
            deliveryModes = List.of(DeliveryBy.PLATFORM);
        }
        Map<String, Object> tags = TagMaterializer.merge(stringMap(p.tags), stringMap(o.tags));
        return new OfferSnapshotView(
                o.id,
                p.id,
                p.familyId,
                p.categoryId,
                o.sellerId,
                o.shopId,
                o.sellerSku,
                p.title,
                o.titleSuffix,
                p.mainImage,
                support.readList(p.variantAttrs, VARIANTS),
                ProductType.valueOf(p.productType),
                p.gtin,
                ItemCondition.valueOf(o.itemCondition),
                saleMode,
                saleMode == SaleMode.SUBSCRIPTION ? BillingMode.RECURRING : BillingMode.ONE_TIME,
                o.fulfillmentType,
                support.read(o.fulfillmentConfig, MAP),
                deliveryModes,
                p.taxCode != null ? p.taxCode : c == null ? null : c.taxCode,
                o.freightTemplateId,
                p.weightLb,
                o.handlingDays,
                support.read(o.returnPolicy, ReturnPolicy.class),
                warranty,
                Boolean.TRUE.equals(o.giftOnly),
                support.read(p.serviceSpec, ServiceSpec.class),
                services,
                support.read(p.compliance, Compliance.class),
                ship,
                tags,
                attrOptions(o, p),
                o.capFlags == null ? 0 : o.capFlags,
                propagatedAttrs(tags),
                OfferStatus.valueOf(o.status),
                ProductStatus.valueOf(p.status),
                o.version,
                p.version,
                ProductSupport.instant(o.firstOnShelfAt),
                c != null && com.yuanyuan.product.domain.listing.ListingCatalog.PERISHABLE.equals(c.restrictedType));
    }

    @Override
    public ProductIndexView getProductForIndex(long productId) {
        ProductRow p = products.selectById(productId);
        if (p == null) {
            throw new BizException(ProductError.PRODUCT_NOT_FOUND);
        }
        return new IndexBatch(List.of(p)).view(p, listOnShelfOffersByProduct(p.id));
    }

    @Override
    public List<ProductIndexView> getProductsForIndex(List<Long> productIds) {
        if (productIds == null || productIds.isEmpty()) {
            return List.of();
        }
        if (productIds.size() > MAX_BATCH) {
            throw new BizException(
                    CommonError.COMMON_INVALID_ARGUMENT,
                    MessageText.variant(CommonError.COMMON_INVALID_ARGUMENT, "product.productBatchLimit"));
        }
        List<Long> ids = productIds.stream().distinct().toList();
        Map<Long, ProductRow> byId =
                products.selectByIds(ids).stream().collect(Collectors.toMap(p -> p.id, Function.identity()));
        if (byId.isEmpty()) {
            return List.of();
        }
        // 在售 offer 一次取齐（快照组装本身是批量的），再按产品分组
        Map<Long, List<OfferSnapshotView>> onShelf = snapshots(offers.selectList(new QueryWrapper<OfferRow>()
                        .in("product_id", byId.keySet())
                        .eq("status", OfferStatus.ON_SHELF.name())
                        .orderByAsc("id")))
                .stream()
                .collect(Collectors.groupingBy(OfferSnapshotView::productId));
        IndexBatch batch = new IndexBatch(byId.values());
        return ids.stream()
                .map(byId::get)
                .filter(Objects::nonNull)
                .map(p -> batch.view(p, onShelf.getOrDefault(p.id, List.of())))
                .toList();
    }

    /**
     * 一批产品建索引视图要的关联数据（全局 review，变更 iteration-5 #856）：款、品牌名、属性一次批量取，类目、路径、前台类目每个类目只查一次；
     * 原先每个产品各查约 12 次，200 个产品的回查要两千多次查询。
     */
    private final class IndexBatch {

        private final Map<Long, ProductFamilyRow> families;
        private final Map<Long, String> brandNames;
        private final Map<Long, ProductLibraryService.IndexAttrs> attrs;
        private final Map<Long, CategoryRow> leaves = new java.util.HashMap<>();
        private final Map<Long, List<CategoryRow>> paths = new java.util.HashMap<>();
        private final Map<Long, List<Long>> frontend = new java.util.HashMap<>();

        IndexBatch(java.util.Collection<ProductRow> rows) {
            families = library.families(
                    rows.stream().map(p -> p.familyId).distinct().toList());
            brandNames = catalog.brandNames(rows.stream()
                    .map(p -> p.brandId)
                    .filter(Objects::nonNull)
                    .distinct()
                    .toList());
            attrs = library.indexAttrs(rows);
        }

        ProductIndexView view(ProductRow p, List<OfferSnapshotView> onShelf) {
            ProductFamilyRow f = families.get(p.familyId);
            if (f == null) {
                // 与逐个读取同口径：款不存在抛 PRODUCT_FAMILY_NOT_FOUND
                f = library.family(p.familyId);
            }
            CategoryRow leaf = leaves.computeIfAbsent(p.categoryId, catalog::categoryIncludingDeleted);
            List<CategoryRow> path = paths.computeIfAbsent(p.categoryId, id -> catalog.pathOf(leaf));
            List<Long> frontendIds = frontend.computeIfAbsent(p.categoryId, frontendCategories::frontendCategoriesOf);
            ProductLibraryService.IndexAttrs a =
                    attrs.getOrDefault(p.id, new ProductLibraryService.IndexAttrs(List.of(), List.of()));
            return indexView(p, onShelf, f, path, frontendIds, p.brandId == null ? null : brandNames.get(p.brandId), a);
        }
    }

    private ProductIndexView indexView(
            ProductRow p,
            List<OfferSnapshotView> onShelf,
            ProductFamilyRow f,
            List<CategoryRow> path,
            List<Long> frontendCategoryIds,
            String brandName,
            ProductLibraryService.IndexAttrs attrs) {
        return new ProductIndexView(
                p.id,
                f.id,
                f.name,
                f.slug,
                p.categoryId,
                path.stream().map(c -> c.id).toList(),
                path.stream().map(c -> c.name).toList(),
                frontendCategoryIds,
                p.brandId,
                brandName,
                ProductType.valueOf(p.productType),
                p.title,
                p.gtin,
                p.modelNumber,
                p.mainImage,
                p.slug,
                productUrl(f, p.id),
                support.readList(p.variantAttrs, VARIANTS),
                attrs.displays(),
                support.readList(p.bulletPoints, STRINGS),
                ProductStatus.valueOf(p.status),
                p.version,
                ProductSupport.instant(p.createdAt),
                ProductSupport.instant(p.updatedAt),
                onShelf,
                attrs.searchable());
    }

    public static String canonicalUrl(ProductFamilyRow f) {
        return "/p/" + f.slug + "-" + f.id;
    }

    public static String productUrl(ProductFamilyRow f, long productId) {
        return canonicalUrl(f) + "?v=" + productId;
    }

    @Override
    public List<Long> searchFallbackProductIds(String keyword, java.util.Collection<Long> categoryIds, int limit) {
        int n = Math.max(1, Math.min(limit, MAX_BATCH));
        QueryWrapper<ProductRow> q = new QueryWrapper<ProductRow>()
                .select("id")
                .eq("status", ProductStatus.ACTIVE.name())
                .ne("product_type", ProductType.SERVICE.name())
                .apply(
                        "EXISTS (SELECT 1 FROM offer o WHERE o.product_id = product.id AND o.status = {0})",
                        OfferStatus.ON_SHELF.name());
        if (categoryIds != null && !categoryIds.isEmpty()) {
            List<Long> expanded = expandCategories(categoryIds);
            if (expanded.isEmpty()) {
                return List.of();
            }
            q.in("category_id", expanded);
        }
        if (keyword != null) {
            java.util.Arrays.stream(keyword.strip().split("\\s+"))
                    .filter(w -> !w.isEmpty())
                    .limit(5)
                    .map(OfferInternalService::escapeLike)
                    .forEach(w -> q.and(
                            t -> t.apply("title LIKE {0}", w + "%").or().apply("title LIKE {0}", "% " + w + "%")));
        }
        return products.selectList(q.orderByDesc("id").last("LIMIT " + n)).stream()
                .map(p -> p.id)
                .toList();
    }

    private List<Long> expandCategories(java.util.Collection<Long> categoryIds) {
        List<CategoryRow> roots = categories.selectByIds(categoryIds);
        if (roots.isEmpty()) {
            return List.of();
        }
        QueryWrapper<CategoryRow> q = new QueryWrapper<CategoryRow>().select("id");
        q.and(t -> {
            for (CategoryRow root : roots) {
                t.or().likeRight("path", root.path);
            }
        });
        return categories.selectList(q).stream().map(c -> c.id).toList();
    }

    private static String escapeLike(String word) {
        return word.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_");
    }

    @Override
    public CursorPage<Long> listIndexableProductIds(Long afterId, int size) {
        int n = Math.max(1, Math.min(size, 1000));
        List<Long> ids = products
                .selectList(new QueryWrapper<ProductRow>()
                        .select("id")
                        .eq("status", ProductStatus.ACTIVE.name())
                        .gt(afterId != null, "id", afterId)
                        .orderByAsc("id")
                        .last("LIMIT " + n))
                .stream()
                .map(p -> p.id)
                .toList();
        return new CursorPage<>(ids, ids.size() < n ? null : String.valueOf(ids.getLast()));
    }
}
