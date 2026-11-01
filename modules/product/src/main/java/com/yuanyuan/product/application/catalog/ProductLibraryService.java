package com.yuanyuan.product.application.catalog;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper;
import com.yuanyuan.common.BizException;
import com.yuanyuan.common.CommonError;
import com.yuanyuan.common.PageQuery;
import com.yuanyuan.common.PageResult;
import com.yuanyuan.events.product.ProductChangeType;
import com.yuanyuan.product.api.AttrValue;
import com.yuanyuan.product.api.AttributeType;
import com.yuanyuan.product.api.CatalogAdminApi.FamilyQuery;
import com.yuanyuan.product.api.CatalogAdminApi.FamilyView;
import com.yuanyuan.product.api.CatalogAdminApi.ProductAdminView;
import com.yuanyuan.product.api.CatalogAdminApi.ProductQuery;
import com.yuanyuan.product.api.CatalogAdminApi.ProductSummaryView;
import com.yuanyuan.product.api.CatalogAdminApi.SaveFamilyCommand;
import com.yuanyuan.product.api.CatalogAdminApi.SaveProductCommand;
import com.yuanyuan.product.api.CatalogAdminApi.SaveProductResult;
import com.yuanyuan.product.api.Compliance;
import com.yuanyuan.product.api.DataSource;
import com.yuanyuan.product.api.FamilyStatus;
import com.yuanyuan.product.api.MediaInput;
import com.yuanyuan.product.api.MediaView;
import com.yuanyuan.product.api.NetContent;
import com.yuanyuan.product.api.ProductError;
import com.yuanyuan.product.api.ProductStatus;
import com.yuanyuan.product.api.ProductType;
import com.yuanyuan.product.api.ServiceSpec;
import com.yuanyuan.product.api.ShipRestriction;
import com.yuanyuan.product.api.ValidationIssue;
import com.yuanyuan.product.api.VariantAttr;
import com.yuanyuan.product.application.ProductSupport;
import com.yuanyuan.product.application.offer.OfferShelfService;
import com.yuanyuan.product.domain.catalog.CatalogRules;
import com.yuanyuan.product.domain.catalog.Gtins;
import com.yuanyuan.product.infrastructure.catalog.AttributeRow;
import com.yuanyuan.product.infrastructure.catalog.CatalogSqlMapper;
import com.yuanyuan.product.infrastructure.catalog.CategoryAttributeRow;
import com.yuanyuan.product.infrastructure.catalog.CategoryRow;
import com.yuanyuan.product.infrastructure.catalog.ProductAttributeValueMapper;
import com.yuanyuan.product.infrastructure.catalog.ProductAttributeValueRow;
import com.yuanyuan.product.infrastructure.catalog.ProductFamilyMapper;
import com.yuanyuan.product.infrastructure.catalog.ProductFamilyRow;
import com.yuanyuan.product.infrastructure.catalog.ProductMapper;
import com.yuanyuan.product.infrastructure.catalog.ProductMediaMapper;
import com.yuanyuan.product.infrastructure.catalog.ProductMediaRow;
import com.yuanyuan.product.infrastructure.catalog.ProductRow;
import com.yuanyuan.product.infrastructure.catalog.ProductVersionMapper;
import com.yuanyuan.product.infrastructure.catalog.ProductVersionRow;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.core.type.TypeReference;

/** 产品库：款与产品的维护、停产与封禁（联动 offer）、查询。 */
@Service
public class ProductLibraryService {

    static final TypeReference<List<Long>> LONGS = new TypeReference<>() {};
    static final TypeReference<List<String>> STRINGS = new TypeReference<>() {};
    public static final TypeReference<List<VariantAttr>> VARIANTS = new TypeReference<>() {};
    static final TypeReference<List<AttrValue>> ATTR_VALUES = new TypeReference<>() {};

    private final ProductFamilyMapper families;
    private final ProductMapper products;
    private final ProductAttributeValueMapper attrValues;
    private final ProductMediaMapper media;
    private final ProductVersionMapper versions;
    private final CatalogSqlMapper sql;
    private final CategoryService catalog;
    private final OfferShelfService shelf;
    private final ProductSupport support;

    ProductLibraryService(
            ProductFamilyMapper families,
            ProductMapper products,
            ProductAttributeValueMapper attrValues,
            ProductMediaMapper media,
            ProductVersionMapper versions,
            CatalogSqlMapper sql,
            CategoryService catalog,
            OfferShelfService shelf,
            ProductSupport support) {
        this.families = families;
        this.products = products;
        this.attrValues = attrValues;
        this.media = media;
        this.versions = versions;
        this.sql = sql;
        this.catalog = catalog;
        this.shelf = shelf;
        this.support = support;
    }

    // ---------- 款 ----------

    @Transactional
    public long saveFamily(SaveFamilyCommand cmd) {
        ProductSupport.require(!ProductSupport.blank(cmd.name()), "Family name is required.");
        catalog.listableLeaf(cmd.categoryId());
        if (cmd.brandId() != null) {
            catalog.brand(cmd.brandId());
        }
        List<Long> variantAttrIds =
                cmd.variantAttrIds() == null ? List.of() : List.copyOf(new HashSet<>(cmd.variantAttrIds()));
        Map<Long, AttributeRow> attrs = catalog.attributesById(variantAttrIds);
        for (Long id : variantAttrIds) {
            AttributeRow a = attrs.get(id);
            if (a == null) {
                throw new BizException(ProductError.PRODUCT_ATTRIBUTE_NOT_FOUND);
            }
            ProductSupport.require(
                    AttributeType.VARIANT.name().equals(a.type), "Variant dimensions must be VARIANT attributes.");
        }
        LocalDateTime now = support.now();
        if (cmd.familyId() == null) {
            ProductFamilyRow f = new ProductFamilyRow();
            f.id = support.nextId();
            f.categoryId = cmd.categoryId();
            f.brandId = cmd.brandId();
            f.name = cmd.name().trim();
            f.modelSeries = cmd.modelSeries();
            f.slug = familySlug(cmd.name(), cmd.brandId(), f.id);
            f.variantAttrIds = support.write(variantAttrIds);
            f.commonAttrs = support.write(cmd.commonAttrs());
            f.status = FamilyStatus.ACTIVE.name();
            f.version = 0;
            f.createdAt = now;
            f.updatedAt = now;
            families.insert(f);
            return f.id;
        }
        ProductFamilyRow f = family(cmd.familyId());
        if (f.categoryId != cmd.categoryId() && hasProducts(f.id)) {
            throw new BizException(ProductError.PRODUCT_CATEGORY_IN_USE);
        }
        int expected = cmd.version() == null ? f.version : cmd.version();
        int n = families.update(
                null,
                new UpdateWrapper<ProductFamilyRow>()
                        .eq("id", f.id)
                        .eq("version", expected)
                        .set("category_id", cmd.categoryId())
                        .set("brand_id", cmd.brandId())
                        .set("name", cmd.name().trim())
                        .set("model_series", cmd.modelSeries())
                        .set("variant_attr_ids", support.write(variantAttrIds))
                        .set("common_attrs", support.write(cmd.commonAttrs()))
                        .set("version", expected + 1)
                        .set("updated_at", now));
        if (n == 0) {
            throw new BizException(ProductError.PRODUCT_VERSION_CONFLICT);
        }
        return f.id;
    }

    private String familySlug(String name, Long brandId, long id) {
        String brand = brandId == null ? "" : catalog.brand(brandId).name + " ";
        return CatalogRules.slug(brand + name, "family-" + id);
    }

    public ProductFamilyRow family(long id) {
        ProductFamilyRow f = families.selectById(id);
        if (f == null) {
            throw new BizException(ProductError.PRODUCT_FAMILY_NOT_FOUND);
        }
        return f;
    }

    private boolean hasProducts(long familyId) {
        return products.selectCount(new QueryWrapper<ProductRow>().eq("family_id", familyId)) > 0;
    }

    public PageResult<FamilyView> searchFamilies(FamilyQuery q, PageQuery page) {
        QueryWrapper<ProductFamilyRow> w = new QueryWrapper<ProductFamilyRow>()
                .eq(q.categoryId() != null, "category_id", q.categoryId())
                .eq(q.brandId() != null, "brand_id", q.brandId())
                .like(!ProductSupport.blank(q.keyword()), "name", q.keyword());
        long total = families.selectCount(w);
        List<ProductFamilyRow> rows = families.selectList(w.orderByDesc("id").last(limit(page)));
        return PageResult.of(familyViews(rows), total, page);
    }

    public FamilyView getFamily(long familyId) {
        return familyViews(List.of(family(familyId))).getFirst();
    }

    private List<FamilyView> familyViews(List<ProductFamilyRow> rows) {
        Map<Long, String> brands =
                catalog.brandNames(rows.stream().map(r -> r.brandId).toList());
        Map<Long, Long> counts = new LinkedHashMap<>();
        if (!rows.isEmpty()) {
            for (ProductRow p : products.selectList(new QueryWrapper<ProductRow>()
                    .select("id", "family_id")
                    .in("family_id", rows.stream().map(r -> r.id).toList()))) {
                counts.merge(p.familyId, 1L, Long::sum);
            }
        }
        return rows.stream()
                .map(f -> new FamilyView(
                        f.id,
                        f.categoryId,
                        f.brandId,
                        brands.get(f.brandId),
                        f.name,
                        f.modelSeries,
                        f.slug,
                        support.readList(f.variantAttrIds, LONGS),
                        support.readList(f.commonAttrs, ATTR_VALUES),
                        FamilyStatus.valueOf(f.status),
                        f.version,
                        counts.getOrDefault(f.id, 0L).intValue()))
                .toList();
    }

    // ---------- 产品 ----------

    @Transactional
    public SaveProductResult saveProduct(SaveProductCommand cmd) {
        long id = support.idempotent(cmd.requestId(), "SAVE_PRODUCT", () -> doSave(cmd, null).id);
        ProductRow p = product(id);
        return new SaveProductResult(p.id, p.version, warnings(cmd));
    }

    /** 新建（审核通过的提交也走这里，source = SELLER）或编辑；返回最新行。 */
    @Transactional
    public ProductRow doSave(SaveProductCommand cmd, Long familyOverride) {
        long familyId = familyOverride != null ? familyOverride : cmd.familyId();
        ProductFamilyRow family = family(familyId);
        CategoryRow category = catalog.listableLeaf(family.categoryId);
        ProductSupport.require(
                !ProductSupport.blank(cmd.title()) && cmd.type() != null, "Title and product type are required.");
        String gtin = Gtins.normalize(cmd.gtin());
        if (cmd.brandId() != null) {
            catalog.brand(cmd.brandId());
        }
        List<VariantAttr> variants = normalizeVariants(family, cmd.variantAttrs());
        validateRequiredAttributes(category.id, cmd.attrs(), variants);
        DataSource source = cmd.source() == null ? DataSource.PLATFORM : cmd.source();
        LocalDateTime now = support.now();
        ProductRow p;
        boolean created = cmd.productId() == null;
        if (created) {
            p = new ProductRow();
            p.id = support.nextId();
            p.familyId = family.id;
            p.categoryId = family.categoryId;
            p.status = ProductStatus.ACTIVE.name();
            p.dataSource = source.name();
            p.version = 0;
            p.isBundle = false;
            p.createdAt = now;
        } else {
            p = product(cmd.productId());
            CatalogRules.requireEditable(ProductStatus.valueOf(p.status));
            CatalogRules.requireCanOverwrite(DataSource.valueOf(p.dataSource), source);
            if (!p.familyId.equals(family.id)) {
                throw new BizException(
                        ProductError.PRODUCT_ILLEGAL_STATE, "A product can't be moved to another family.");
            }
        }
        p.productType = cmd.type().name();
        p.gtin = gtin;
        p.brandId = cmd.brandId() != null ? cmd.brandId() : family.brandId;
        p.modelNumber = cmd.modelNumber();
        p.title = cmd.title().trim();
        p.variantAttrs = support.write(variants);
        p.variantKey = CatalogRules.variantKey(variants);
        p.mainImage = cmd.mainImage() != null ? cmd.mainImage() : firstImage(cmd.media());
        p.taxCode = cmd.taxCode() != null ? cmd.taxCode() : category.taxCode;
        p.weightLb = cmd.weightLb();
        p.serviceSpec = cmd.type() == ProductType.SERVICE ? support.write(cmd.serviceSpec()) : null;
        p.compliance = support.write(cmd.compliance());
        p.shipRestriction = support.write(cmd.shipRestriction());
        p.slug = CatalogRules.slug(cmd.title(), "product-" + p.id);
        p.bulletPoints = support.write(cmd.bulletPoints());
        p.inTheBox = support.write(cmd.inTheBox());
        NetContent nc = cmd.netContent();
        p.netContent = nc == null ? null : nc.value();
        p.netContentUnit = nc == null ? null : nc.unit();
        p.unitCount = nc == null ? null : nc.unitCount();
        p.updatedAt = now;
        try {
            if (created) {
                products.insert(p);
            } else {
                int expected = cmd.version() == null ? p.version : cmd.version();
                int n = products.update(null, productUpdate(p, expected).set("data_source", source.name()));
                if (n == 0) {
                    throw new BizException(ProductError.PRODUCT_VERSION_CONFLICT);
                }
                p.version = expected + 1;
                p.dataSource = source.name();
            }
        } catch (DuplicateKeyException e) {
            throw duplicate(e);
        }
        replaceAttributes(p.id, cmd.attrs(), source);
        replaceMedia(p.id, cmd.media(), now);
        if (cmd.detailHtml() != null) {
            sql.upsertDetail(p.id, sanitize(cmd.detailHtml()), now);
        }
        snapshot(p, cmd.operatorId(), now);
        // 运营建品与审核通过的产品创建即 ACTIVE，只发 CREATED（不再另发 ACTIVATED）
        support.productChanged(
                p.id, p.familyId, created ? ProductChangeType.CREATED : ProductChangeType.EDITED, p.version);
        return p;
    }

    /** 只允许字段级修改（修改建议审核通过）：title、modelNumber、mainImage、bulletPoints、inTheBox、detailHtml、weightLb、taxCode。 */
    @Transactional
    public ProductRow applyEdit(long productId, Map<String, Object> fields, long operatorId) {
        ProductRow p = product(productId);
        CatalogRules.requireEditable(ProductStatus.valueOf(p.status));
        LocalDateTime now = support.now();
        for (Map.Entry<String, Object> e : fields.entrySet()) {
            Object v = e.getValue();
            switch (e.getKey()) {
                case "title" -> p.title = String.valueOf(v);
                case "modelNumber" -> p.modelNumber = v == null ? null : String.valueOf(v);
                case "mainImage" -> p.mainImage = v == null ? null : String.valueOf(v);
                case "bulletPoints" -> p.bulletPoints = support.write(v);
                case "inTheBox" -> p.inTheBox = support.write(v);
                case "weightLb" -> p.weightLb = v == null ? null : new java.math.BigDecimal(String.valueOf(v));
                case "taxCode" -> p.taxCode = v == null ? null : String.valueOf(v);
                case "detailHtml" -> sql.upsertDetail(p.id, sanitize(String.valueOf(v)), now);
                default ->
                    throw new BizException(
                            CommonError.COMMON_INVALID_ARGUMENT, "Field " + e.getKey() + " can't be edited.");
            }
        }
        p.updatedAt = now;
        int n = products.update(null, productUpdate(p, p.version));
        if (n == 0) {
            throw new BizException(ProductError.PRODUCT_VERSION_CONFLICT);
        }
        p.version = p.version + 1;
        snapshot(p, operatorId, now);
        support.productChanged(p.id, p.familyId, ProductChangeType.EDITED, p.version);
        return p;
    }

    private UpdateWrapper<ProductRow> productUpdate(ProductRow p, int expected) {
        return new UpdateWrapper<ProductRow>()
                .eq("id", p.id)
                .eq("version", expected)
                .set("product_type", p.productType)
                .set("gtin", p.gtin)
                .set("brand_id", p.brandId)
                .set("model_number", p.modelNumber)
                .set("title", p.title)
                .set("variant_attrs", p.variantAttrs)
                .set("variant_key", p.variantKey)
                .set("main_image", p.mainImage)
                .set("tax_code", p.taxCode)
                .set("weight_lb", p.weightLb)
                .set("service_spec", p.serviceSpec)
                .set("compliance", p.compliance)
                .set("ship_restriction", p.shipRestriction)
                .set("slug", p.slug)
                .set("bullet_points", p.bulletPoints)
                .set("in_the_box", p.inTheBox)
                .set("net_content", p.netContent)
                .set("net_content_unit", p.netContentUnit)
                .set("unit_count", p.unitCount)
                .set("version", expected + 1)
                .set("updated_at", p.updatedAt);
    }

    private static BizException duplicate(DuplicateKeyException e) {
        String msg = String.valueOf(e.getMessage());
        if (msg.contains("uk_gtin")) {
            return new BizException(ProductError.PRODUCT_GTIN_TAKEN);
        }
        return new BizException(ProductError.PRODUCT_VARIANT_DUPLICATED);
    }

    /** 变体维度必须与款一致：每个维度一个取值，取值来自该属性的可选值。 */
    private List<VariantAttr> normalizeVariants(ProductFamilyRow family, List<VariantAttr> input) {
        List<Long> dims = support.readList(family.variantAttrIds, LONGS);
        List<VariantAttr> list = input == null ? List.of() : input;
        Map<Long, VariantAttr> byAttr =
                list.stream().collect(Collectors.toMap(VariantAttr::attrId, v -> v, (a, b) -> b));
        if (!byAttr.keySet().equals(new HashSet<>(dims))) {
            throw new BizException(
                    CommonError.COMMON_INVALID_ARGUMENT, "Variant values must match the family's variant dimensions.");
        }
        Map<Long, Map<Long, String>> names = catalog.valueNames(dims);
        List<VariantAttr> out = new ArrayList<>();
        for (Long d : dims) {
            VariantAttr v = byAttr.get(d);
            String name = names.getOrDefault(d, Map.of()).get(v.valueId());
            if (name == null) {
                throw new BizException(CommonError.COMMON_INVALID_ARGUMENT, "Unknown variant value.");
            }
            out.add(new VariantAttr(d, v.valueId(), name));
        }
        return out;
    }

    private void validateRequiredAttributes(long categoryId, List<AttrValue> attrs, List<VariantAttr> variants) {
        Set<Long> present = new HashSet<>();
        if (attrs != null) {
            attrs.stream().filter(ProductLibraryService::hasValue).forEach(a -> present.add(a.attrId()));
        }
        variants.forEach(v -> present.add(v.attrId()));
        Map<Long, CategoryAttributeRow> template = catalog.templateOf(categoryId);
        List<Long> missing = template.values().stream()
                .filter(t -> Boolean.TRUE.equals(t.required) && !present.contains(t.attributeId))
                .map(t -> t.attributeId)
                .toList();
        if (!missing.isEmpty()) {
            Map<Long, AttributeRow> a = catalog.attributesById(missing);
            throw new BizException(
                    ProductError.PRODUCT_REQUIRED_ATTRIBUTE_MISSING,
                    ProductError.PRODUCT_REQUIRED_ATTRIBUTE_MISSING.defaultMessage(),
                    Map.of(
                            "attributes",
                            missing.stream().map(id -> a.get(id).code).toList()));
        }
    }

    private static boolean hasValue(AttrValue a) {
        return (a.valueIds() != null && !a.valueIds().isEmpty())
                || !ProductSupport.blank(a.text())
                || a.number() != null;
    }

    private void replaceAttributes(long productId, List<AttrValue> attrs, DataSource source) {
        attrValues.delete(new QueryWrapper<ProductAttributeValueRow>().eq("product_id", productId));
        if (attrs == null) {
            return;
        }
        for (AttrValue a : attrs) {
            if (!hasValue(a)) {
                continue;
            }
            List<Long> valueIds = a.valueIds() == null || a.valueIds().isEmpty()
                    ? java.util.Collections.singletonList(null)
                    : a.valueIds();
            for (Long valueId : valueIds) {
                ProductAttributeValueRow r = new ProductAttributeValueRow();
                r.id = support.nextId();
                r.productId = productId;
                r.attributeId = a.attrId();
                r.valueId = valueId;
                r.textValue = a.text();
                r.numValue = a.number();
                r.source = source.name();
                attrValues.insert(r);
            }
        }
    }

    private void replaceMedia(long productId, List<MediaInput> list, LocalDateTime now) {
        if (list == null) {
            return;
        }
        media.delete(new QueryWrapper<ProductMediaRow>().eq("product_id", productId));
        int sort = 0;
        for (MediaInput m : list) {
            ProductSupport.require(!ProductSupport.blank(m.url()), "Media url is required.");
            ProductMediaRow r = new ProductMediaRow();
            r.id = support.nextId();
            r.productId = productId;
            r.mediaType = m.mediaType() == null ? "IMAGE" : m.mediaType();
            r.url = m.url();
            r.altText = m.altText();
            r.sort = sort++;
            r.createdAt = now;
            media.insert(r);
        }
    }

    private static String firstImage(List<MediaInput> list) {
        return list == null
                ? null
                : list.stream()
                        .filter(m -> m.mediaType() == null || "IMAGE".equals(m.mediaType()))
                        .map(MediaInput::url)
                        .findFirst()
                        .orElse(null);
    }

    /** 图文按白名单净化（jsoup Safelist.relaxed：常见排版、图片与表格；链接与图片只允许 http / https）。 */
    public static String sanitize(String html) {
        return org.jsoup.Jsoup.clean(html, org.jsoup.safety.Safelist.relaxed());
    }

    private void snapshot(ProductRow p, long operatorId, LocalDateTime now) {
        ProductVersionRow v = new ProductVersionRow();
        v.id = support.nextId();
        v.productId = p.id;
        v.version = p.version;
        v.content = support.write(p);
        v.operatorId = operatorId;
        v.createdAt = now;
        versions.insert(v);
    }

    private static List<ValidationIssue> warnings(SaveProductCommand cmd) {
        List<ValidationIssue> out = new ArrayList<>();
        if (cmd.bulletPoints() != null
                && (cmd.bulletPoints().size() < 3 || cmd.bulletPoints().size() > 6)) {
            out.add(new ValidationIssue("bulletPoints", "BULLET_POINTS_COUNT", "Use 3 to 6 key features."));
        }
        if (cmd.mainImage() == null && firstImage(cmd.media()) == null) {
            out.add(new ValidationIssue("mainImage", "MAIN_IMAGE_MISSING", "Add a main image."));
        }
        if (cmd.type() == ProductType.GOODS && cmd.weightLb() == null) {
            out.add(new ValidationIssue(
                    "weightLb", "WEIGHT_MISSING", "Physical offers need the product weight before going on sale."));
        }
        return out;
    }

    public ProductRow product(long id) {
        ProductRow p = products.selectById(id);
        if (p == null) {
            throw new BizException(ProductError.PRODUCT_NOT_FOUND);
        }
        return p;
    }

    // ---------- 停产与封禁 ----------

    @Transactional
    public void retireProduct(long productId, String reason, long operatorId) {
        ProductRow p = product(productId);
        ProductStatus to = CatalogRules.retire(ProductStatus.valueOf(p.status));
        changeStatus(p, to, reason, operatorId);
        shelf.offShelfAllOfProduct(productId, "PRODUCT_RETIRED");
        support.productChanged(p.id, p.familyId, ProductChangeType.RETIRED, p.version);
    }

    @Transactional
    public void blockProduct(long productId, String reason, long operatorId) {
        ProductSupport.require(!ProductSupport.blank(reason), "A reason is required.");
        ProductRow p = product(productId);
        ProductStatus to = CatalogRules.block(ProductStatus.valueOf(p.status));
        changeStatus(p, to, reason, operatorId);
        shelf.banAllOfProduct(productId, "PRODUCT_BLOCKED:" + reason, operatorId);
        support.productChanged(p.id, p.familyId, ProductChangeType.BLOCKED, p.version);
    }

    private void changeStatus(ProductRow p, ProductStatus to, String reason, long operatorId) {
        LocalDateTime now = support.now();
        int n = products.update(
                null,
                new UpdateWrapper<ProductRow>()
                        .eq("id", p.id)
                        .eq("version", p.version)
                        .set("status", to.name())
                        .set("status_reason", reason)
                        .set("version", p.version + 1)
                        .set("updated_at", now));
        if (n == 0) {
            throw new BizException(ProductError.PRODUCT_VERSION_CONFLICT);
        }
        p.status = to.name();
        p.statusReason = reason;
        p.version = p.version + 1;
        p.updatedAt = now;
        snapshot(p, operatorId, now);
    }

    // ---------- 查询 ----------

    public PageResult<ProductSummaryView> searchProducts(ProductQuery q, PageQuery page) {
        QueryWrapper<ProductRow> w = new QueryWrapper<ProductRow>()
                .eq(q.familyId() != null, "family_id", q.familyId())
                .eq(q.categoryId() != null, "category_id", q.categoryId())
                .eq(q.brandId() != null, "brand_id", q.brandId())
                .eq(
                        q.status() != null,
                        "status",
                        q.status() == null ? null : q.status().name());
        if (!ProductSupport.blank(q.keyword())) {
            String k = q.keyword().trim();
            w.and(x -> x.like("title", k)
                    .or()
                    .eq("gtin", Gtins.isValid(k) ? Gtins.normalize(k) : k)
                    .or()
                    .eq("model_number", k));
        }
        long total = products.selectCount(w);
        List<ProductRow> rows = products.selectList(w.orderByDesc("id").last(limit(page)));
        return PageResult.of(rows.stream().map(this::summary).toList(), total, page);
    }

    public ProductSummaryView summary(ProductRow p) {
        return new ProductSummaryView(
                p.id,
                p.familyId,
                p.categoryId,
                p.title,
                p.gtin,
                p.brandId,
                p.modelNumber,
                p.mainImage,
                support.readList(p.variantAttrs, VARIANTS),
                ProductType.valueOf(p.productType),
                ProductStatus.valueOf(p.status),
                p.version);
    }

    public ProductAdminView getProduct(long productId) {
        ProductRow p = product(productId);
        return new ProductAdminView(
                p.id,
                p.familyId,
                p.categoryId,
                ProductType.valueOf(p.productType),
                p.gtin,
                p.brandId,
                p.modelNumber,
                p.title,
                support.readList(p.variantAttrs, VARIANTS),
                attrValuesOf(p.id),
                p.mainImage,
                mediaOf(p.id),
                sql.detailOf(p.id),
                p.taxCode,
                p.weightLb,
                support.read(p.serviceSpec, ServiceSpec.class),
                support.read(p.compliance, Compliance.class),
                support.read(p.shipRestriction, ShipRestriction.class),
                support.readList(p.bulletPoints, STRINGS),
                support.readList(p.inTheBox, STRINGS),
                p.netContent == null ? null : new NetContent(p.netContent, p.netContentUnit, p.unitCount),
                p.slug,
                ProductStatus.valueOf(p.status),
                p.statusReason,
                DataSource.valueOf(p.dataSource),
                p.version);
    }

    public List<AttrValue> attrValuesOf(long productId) {
        Map<Long, List<ProductAttributeValueRow>> byAttr = attrValueRows(productId).stream()
                .collect(Collectors.groupingBy(r -> r.attributeId, LinkedHashMap::new, Collectors.toList()));
        return byAttr.entrySet().stream()
                .map(e -> {
                    List<ProductAttributeValueRow> rows = e.getValue();
                    List<Long> valueIds = rows.stream()
                            .map(r -> r.valueId)
                            .filter(java.util.Objects::nonNull)
                            .toList();
                    return new AttrValue(e.getKey(), valueIds, rows.getFirst().textValue, rows.getFirst().numValue);
                })
                .toList();
    }

    /** 展示用规格属性（按类目模板排序，searchable 来自模板）。 */
    public List<com.yuanyuan.product.api.AttrDisplay> attrDisplays(ProductRow p) {
        List<ProductAttributeValueRow> rows = attrValueRows(p.id);
        Set<Long> attrIds =
                rows.stream().map(r -> r.attributeId).collect(Collectors.toCollection(java.util.LinkedHashSet::new));
        Map<Long, AttributeRow> attrs = catalog.attributesById(attrIds);
        Map<Long, Map<Long, String>> names = catalog.valueNames(attrIds);
        Map<Long, CategoryAttributeRow> template = catalog.templateOf(p.categoryId);
        Map<Long, List<ProductAttributeValueRow>> byAttr = rows.stream()
                .collect(Collectors.groupingBy(r -> r.attributeId, LinkedHashMap::new, Collectors.toList()));
        return byAttr.entrySet().stream()
                .filter(e -> attrs.containsKey(e.getKey()))
                .sorted(Comparator.comparingInt(
                        e -> template.containsKey(e.getKey()) ? template.get(e.getKey()).sort : Integer.MAX_VALUE))
                .map(e -> {
                    AttributeRow a = attrs.get(e.getKey());
                    List<String> vals = new ArrayList<>();
                    java.math.BigDecimal num = null;
                    for (ProductAttributeValueRow r : e.getValue()) {
                        if (r.valueId != null) {
                            vals.add(names.getOrDefault(a.id, Map.of())
                                    .getOrDefault(r.valueId, String.valueOf(r.valueId)));
                        } else if (r.textValue != null) {
                            vals.add(r.textValue);
                        }
                        if (r.numValue != null) {
                            num = r.numValue;
                        }
                    }
                    CategoryAttributeRow t = template.get(a.id);
                    return new com.yuanyuan.product.api.AttrDisplay(
                            a.id,
                            a.code,
                            a.name,
                            a.unit,
                            a.type,
                            vals,
                            num,
                            t != null && Boolean.TRUE.equals(t.searchable));
                })
                .toList();
    }

    /** 搜索索引用：类目模板中 searchable 的属性值，枚举属性每个取值一条（带 valueId），按模板排序。 */
    public List<com.yuanyuan.product.api.OfferInternalApi.IndexAttrValue> searchableAttrValues(ProductRow p) {
        Map<Long, CategoryAttributeRow> template = catalog.templateOf(p.categoryId);
        List<ProductAttributeValueRow> rows = attrValueRows(p.id).stream()
                .filter(r -> template.containsKey(r.attributeId)
                        && Boolean.TRUE.equals(template.get(r.attributeId).searchable))
                .sorted(Comparator.comparingInt((ProductAttributeValueRow r) -> {
                            Integer sort = template.get(r.attributeId).sort;
                            return sort == null ? 0 : sort;
                        })
                        .thenComparingLong(r -> r.attributeId))
                .toList();
        if (rows.isEmpty()) {
            return List.of();
        }
        Set<Long> attrIds =
                rows.stream().map(r -> r.attributeId).collect(Collectors.toCollection(java.util.LinkedHashSet::new));
        Map<Long, AttributeRow> attrs = catalog.attributesById(attrIds);
        Map<Long, Map<Long, String>> names = catalog.valueNames(attrIds);
        List<com.yuanyuan.product.api.OfferInternalApi.IndexAttrValue> out = new ArrayList<>();
        for (ProductAttributeValueRow r : rows) {
            AttributeRow a = attrs.get(r.attributeId);
            if (a == null) {
                continue;
            }
            String value = r.valueId != null
                    ? names.getOrDefault(a.id, Map.of()).getOrDefault(r.valueId, String.valueOf(r.valueId))
                    : r.textValue;
            out.add(new com.yuanyuan.product.api.OfferInternalApi.IndexAttrValue(
                    a.id, a.name, r.valueId, value, r.numValue));
        }
        return out;
    }

    public List<ProductAttributeValueRow> attrValueRows(long productId) {
        return attrValues.selectList(new QueryWrapper<ProductAttributeValueRow>()
                .eq("product_id", productId)
                .orderByAsc("id"));
    }

    public List<MediaView> mediaOf(long productId) {
        return media
                .selectList(new QueryWrapper<ProductMediaRow>()
                        .eq("product_id", productId)
                        .orderByAsc("sort"))
                .stream()
                .map(m -> new MediaView(m.id, m.mediaType, m.url, m.altText, m.sort))
                .toList();
    }

    public String detailOf(long productId) {
        return sql.detailOf(productId);
    }

    public List<ProductRow> siblings(long familyId) {
        return products.selectList(
                new QueryWrapper<ProductRow>().eq("family_id", familyId).orderByAsc("id"));
    }

    static String limit(PageQuery page) {
        return "LIMIT " + page.size() + " OFFSET " + page.offset();
    }
}
