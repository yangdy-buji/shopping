package com.yuanyuan.product.application.listing;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.yuanyuan.common.model.FulfillmentType;
import com.yuanyuan.common.site.SiteContext;
import com.yuanyuan.product.api.ReturnPolicy;
import com.yuanyuan.product.api.VariantAttr;
import com.yuanyuan.product.application.ProductSupport;
import com.yuanyuan.product.application.catalog.CategoryService;
import com.yuanyuan.product.application.catalog.ProductLibraryService;
import com.yuanyuan.product.domain.listing.ListingCatalog;
import com.yuanyuan.product.infrastructure.catalog.AttributeRow;
import com.yuanyuan.product.infrastructure.catalog.AttributeValueMapper;
import com.yuanyuan.product.infrastructure.catalog.AttributeValueRow;
import com.yuanyuan.product.infrastructure.catalog.BrandMapper;
import com.yuanyuan.product.infrastructure.catalog.BrandRow;
import com.yuanyuan.product.infrastructure.catalog.CategoryAttributeMapper;
import com.yuanyuan.product.infrastructure.catalog.CategoryAttributeRow;
import com.yuanyuan.product.infrastructure.catalog.CategoryMapper;
import com.yuanyuan.product.infrastructure.catalog.CategoryRow;
import com.yuanyuan.product.infrastructure.catalog.ProductMapper;
import com.yuanyuan.product.infrastructure.catalog.ProductRow;
import com.yuanyuan.product.infrastructure.offer.OfferMapper;
import com.yuanyuan.product.infrastructure.offer.OfferRow;
import com.yuanyuan.product.infrastructure.offer.WarrantyTermsMapper;
import com.yuanyuan.product.infrastructure.offer.WarrantyTermsRow;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.springframework.stereotype.Component;
import tools.jackson.core.type.TypeReference;

/**
 * {@link ListingCatalogSource} 的实现：读 catalog / offer 子域的表（同一模块），只读、无副作用。
 *
 * <p>合规必填取类目 compliance_flags（PROP65 / HAZMAT / CHILDREN / BATTERIES）；单位价格类目没有专门的列，
 * 约定 compliance_flags 中的 {@code NET_CONTENT} 表示要求 netContent（净含量标注本身是 FPLA 的合规要求，见设计变更记录）。
 */
@Component
class CatalogListingSource implements ListingCatalogSource {

    /** compliance_flags 中表示“要求 netContent”的标记（不作为合规字段传给校验器）。 */
    static final String NET_CONTENT_FLAG = "NET_CONTENT";

    private static final Set<String> COMPLIANCE = Set.of("PROP65", "HAZMAT", "CHILDREN", "BATTERIES");
    private static final TypeReference<List<String>> STRINGS = new TypeReference<>() {};

    private final ComplianceRuleBook ruleBook;
    private final CategoryMapper categories;
    private final CategoryAttributeMapper templates;
    private final AttributeValueMapper values;
    private final BrandMapper brands;
    private final ProductMapper products;
    private final OfferMapper offers;
    private final WarrantyTermsMapper warranties;
    private final CategoryService catalog;
    private final ProductSupport support;

    CatalogListingSource(
            CategoryMapper categories,
            CategoryAttributeMapper templates,
            AttributeValueMapper values,
            BrandMapper brands,
            ProductMapper products,
            OfferMapper offers,
            WarrantyTermsMapper warranties,
            CategoryService catalog,
            ProductSupport support,
            ComplianceRuleBook ruleBook) {
        this.ruleBook = ruleBook;
        this.categories = categories;
        this.templates = templates;
        this.values = values;
        this.brands = brands;
        this.products = products;
        this.offers = offers;
        this.warranties = warranties;
        this.catalog = catalog;
        this.support = support;
    }

    @Override
    public Optional<ListingCatalog.Category> findCategory(long categoryId) {
        CategoryRow c = categories.selectById(categoryId);
        if (c == null || Boolean.TRUE.equals(c.deleted)) {
            return Optional.empty();
        }
        String path = catalog.pathOf(c).stream().map(r -> r.name).collect(Collectors.joining(" > "));
        return Optional.of(toCategory(c, path, Boolean.TRUE.equals(c.isLeaf) ? template(c.id) : List.of()));
    }

    private ListingCatalog.Category toCategory(CategoryRow c, String path, List<ListingCatalog.Attribute> attrs) {
        Set<String> flags = new HashSet<>();
        for (String f : support.readList(c.complianceFlags, STRINGS)) {
            if (f != null) {
                flags.add(f.trim().toUpperCase(Locale.ROOT));
            }
        }
        // 规则库的类目必备警示与类目自身的标记取并集（只增不减，已有类目的要求不会被放宽）
        flags.addAll(ruleBook.current().requiredFlags(c.path));
        boolean netContent = flags.contains(NET_CONTENT_FLAG);
        flags.retainAll(COMPLIANCE);
        return new ListingCatalog.Category(
                c.id,
                c.name,
                path,
                Boolean.TRUE.equals(c.isLeaf),
                "ENABLED".equals(c.status),
                c.restrictedType,
                flags,
                netContent,
                attrs,
                hasDefaultReturnPolicy(c));
    }

    /**
     * 与 CatalogListingConverter.returnPolicy 同一解析：解析不出默认即视为没有（变更 iteration-5 #793）。中国站是否支持七天无理由由
     * 发品人按商品写明，类目默认只对生鲜有效（时限只在类目上，cn-#167）。
     */
    private boolean hasDefaultReturnPolicy(CategoryRow c) {
        ReturnPolicy def = support.read(c.defaultReturnPolicy, ReturnPolicy.class);
        return def != null && (!SiteContext.chinaSite() || def.qualityHours() != null);
    }

    /** 类目模板：按 category_attribute.sort，只含未删除的属性与可选值。 */
    private List<ListingCatalog.Attribute> template(long categoryId) {
        List<CategoryAttributeRow> rows = templates.selectList(new QueryWrapper<CategoryAttributeRow>()
                .eq("category_id", categoryId)
                .orderByAsc("sort", "id"));
        Map<Long, AttributeRow> attrs =
                catalog.attributesById(rows.stream().map(r -> r.attributeId).toList());
        List<Long> live = attrs.values().stream()
                .filter(a -> !Boolean.TRUE.equals(a.deleted))
                .map(a -> a.id)
                .toList();
        Map<Long, List<String>> allowed = live.isEmpty()
                ? Map.of()
                : values
                        .selectList(new QueryWrapper<AttributeValueRow>()
                                .in("attribute_id", live)
                                .eq("deleted", false)
                                .orderByAsc("sort", "id"))
                        .stream()
                        .collect(Collectors.groupingBy(
                                v -> v.attributeId, Collectors.mapping(v -> v.value, Collectors.toList())));
        List<ListingCatalog.Attribute> out = new ArrayList<>();
        for (CategoryAttributeRow r : rows) {
            AttributeRow a = attrs.get(r.attributeId);
            if (a == null || Boolean.TRUE.equals(a.deleted)) {
                continue;
            }
            out.add(new ListingCatalog.Attribute(
                    a.code,
                    a.name,
                    a.type,
                    a.inputType,
                    a.unit,
                    Boolean.TRUE.equals(r.required),
                    allowed.getOrDefault(a.id, List.of())));
        }
        return out;
    }

    @Override
    public List<ListingCatalog.Category> searchLeafCategories(String query, int limit) {
        List<CategoryRow> all = categories.selectList(
                new QueryWrapper<CategoryRow>().eq("deleted", false).orderByAsc("sort", "id"));
        Map<Long, CategoryRow> byId = all.stream().collect(Collectors.toMap(r -> r.id, Function.identity()));
        String q = query == null ? "" : query.trim().toLowerCase(Locale.ROOT);
        record Hit(CategoryRow row, String path, int rank) {}
        List<Hit> hits = new ArrayList<>();
        for (CategoryRow c : all) {
            if (!Boolean.TRUE.equals(c.isLeaf) || !"ENABLED".equals(c.status)) {
                continue;
            }
            String path = pathNames(c, byId);
            int rank = ListingCatalog.searchRank(c.name, path, q);
            if (rank < 0) {
                continue;
            }
            hits.add(new Hit(c, path, rank));
        }
        return hits.stream()
                .sorted(Comparator.comparingInt(Hit::rank)) // 稳定排序：同档保持 sort、id 顺序
                .limit(Math.max(1, limit))
                .map(h -> toCategory(h.row(), h.path(), List.of()))
                .toList();
    }

    private static String pathNames(CategoryRow leaf, Map<Long, CategoryRow> byId) {
        List<String> names = new ArrayList<>();
        for (String part : leaf.path.split("/")) {
            if (!part.isEmpty()) {
                CategoryRow r = byId.get(Long.parseLong(part));
                if (r != null) {
                    names.add(r.name);
                }
            }
        }
        return String.join(" > ", names);
    }

    @Override
    public Optional<ListingCatalog.Brand> findBrand(String name) {
        if (name == null || name.isBlank()) {
            return Optional.empty();
        }
        String wanted = name.trim();
        // 库的排序规则大小写不敏感；Java 侧再按 equalsIgnoreCase 收紧（防止排序规则改变后行为漂移）
        return brands
                .selectList(new QueryWrapper<BrandRow>()
                        .eq("name", wanted)
                        .eq("status", "ENABLED")
                        .eq("deleted", false))
                .stream()
                .filter(b -> b.name.trim().equalsIgnoreCase(wanted))
                .findFirst()
                .map(b -> new ListingCatalog.Brand(b.id, b.name));
    }

    @Override
    public Optional<ListingCatalog.GtinMapping> findProductByGtin(String gtin14) {
        ProductRow p = products.selectOne(new QueryWrapper<ProductRow>()
                .eq("gtin", gtin14)
                .eq("deleted_id", 0)
                .last("LIMIT 1"));
        if (p == null) {
            return Optional.empty();
        }
        List<VariantAttr> variants = support.readList(p.variantAttrs, ProductLibraryService.VARIANTS);
        Map<Long, AttributeRow> attrs = catalog.attributesById(
                variants.stream().map(VariantAttr::attrId).toList());
        Map<String, String> byCode = new LinkedHashMap<>();
        for (VariantAttr v : variants) {
            AttributeRow a = attrs.get(v.attrId());
            if (a != null) {
                byCode.put(a.code, v.value());
            }
        }
        return Optional.of(new ListingCatalog.GtinMapping(p.id, p.familyId, p.brandId, byCode));
    }

    @Override
    public Optional<ListingCatalog.SkuOwner> findOfferBySellerSku(long sellerId, String sellerSku) {
        if (sellerSku == null || sellerSku.isBlank()) {
            return Optional.empty();
        }
        OfferRow o = offers.selectOne(new QueryWrapper<OfferRow>()
                .select("id", "product_id", "family_id")
                .eq("seller_id", sellerId)
                .eq("seller_sku", sellerSku.trim())
                .eq("deleted_id", 0)
                .last("LIMIT 1"));
        return o == null ? Optional.empty() : Optional.of(new ListingCatalog.SkuOwner(o.id, o.productId, o.familyId));
    }

    @Override
    public boolean warrantyTermsUsable(long sellerId, long warrantyTermsId) {
        WarrantyTermsRow w = warranties.selectById(warrantyTermsId);
        return w != null && w.sellerId == sellerId && "ACTIVE".equals(w.status);
    }

    @Override
    public boolean serviceOfferUsable(long sellerId, long serviceOfferId) {
        OfferRow o = offers.selectById(serviceOfferId);
        return o != null
                && !o.deleted()
                && o.sellerId == sellerId
                && o.fulfillmentType == FulfillmentType.SERVICE_APPOINTMENT;
    }

    @Override
    public Map<Long, String> offerStatuses(Collection<Long> offerIds) {
        List<Long> ids = offerIds.stream().filter(Objects::nonNull).distinct().toList();
        if (ids.isEmpty()) {
            return Map.of();
        }
        return offers
                .selectList(new QueryWrapper<OfferRow>().select("id", "status").in("id", ids))
                .stream()
                .collect(Collectors.toMap(o -> o.id, o -> o.status));
    }
}
