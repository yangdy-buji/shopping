package com.yuanyuan.product.application.catalog;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper;
import com.yuanyuan.common.BizException;
import com.yuanyuan.common.CommonError;
import com.yuanyuan.common.PageQuery;
import com.yuanyuan.common.PageResult;
import com.yuanyuan.common.i18n.MessageText;
import com.yuanyuan.events.product.ProductChangeType;
import com.yuanyuan.events.product.ProductChanged;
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
import com.yuanyuan.product.infrastructure.catalog.CategoryRow;
import com.yuanyuan.product.infrastructure.catalog.ProductFamilyMapper;
import com.yuanyuan.product.infrastructure.catalog.ProductFamilyRow;
import com.yuanyuan.product.infrastructure.catalog.ProductMapper;
import com.yuanyuan.product.infrastructure.catalog.ProductMediaMapper;
import com.yuanyuan.product.infrastructure.catalog.ProductMediaRow;
import com.yuanyuan.product.infrastructure.catalog.ProductRow;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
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
    private final ProductMediaMapper media;
    private final ProductContentWriter content;
    private final ProductAttributeViews attributeViews;
    private final CatalogSqlMapper sql;
    private final CategoryService catalog;
    private final OfferShelfService shelf;
    private final ProductSupport support;

    ProductLibraryService(
            ProductFamilyMapper families,
            ProductMapper products,
            ProductMediaMapper media,
            ProductContentWriter content,
            ProductAttributeViews attributeViews,
            CatalogSqlMapper sql,
            CategoryService catalog,
            OfferShelfService shelf,
            ProductSupport support) {
        this.families = families;
        this.products = products;
        this.media = media;
        this.content = content;
        this.attributeViews = attributeViews;
        this.sql = sql;
        this.catalog = catalog;
        this.shelf = shelf;
        this.support = support;
    }

    // ---------- 款 ----------

    /**
     * 新建或修改款式：名称必填、类目须是可发品的叶子类目、品牌存在、销售属性维度都须是 VARIANT 类型的属性（去重）。新建时生成 slug；
     * 修改时已有产品的款式不能换类目，按 version 条件更新（未带 version 时取当前版本），冲突报 PRODUCT_VERSION_CONFLICT。返回款式 id。
     */
    @Transactional
    public long saveFamily(SaveFamilyCommand cmd) {
        ProductSupport.require(
                !ProductSupport.blank(cmd.name()),
                MessageText.variant(CommonError.COMMON_INVALID_ARGUMENT, "product.familyNameRequired"));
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
                    AttributeType.VARIANT.name().equals(a.type),
                    MessageText.variant(CommonError.COMMON_INVALID_ARGUMENT, "product.variantDimensions"));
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
        ProductFamilyRow f = liveFamily(cmd.familyId());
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

    /** 一批款（不存在的不返回）。 */
    public Map<Long, ProductFamilyRow> families(java.util.Collection<Long> ids) {
        if (ids.isEmpty()) {
            return Map.of();
        }
        return families.selectByIds(ids).stream().collect(Collectors.toMap(f -> f.id, f -> f, (a, b) -> a));
    }

    static final int MODEL_SCAN_BATCH = 500;

    /**
     * 同品牌、型号规范化（{@link com.yuanyuan.product.domain.catalog.ProductMatching#normalizeModel}）后相等的产品，按 id 升序。
     * 规范化在 SQL 里做不了，按 id 游标每批 {@link #MODEL_SCAN_BATCH} 条扫完该品牌全部有型号的产品——原先只取无序的前 500 行，
     * 品牌产品多时会漏掉真正的命中而重复建品（全局 review，变更 iteration-5 #856）。
     *
     * @param categoryId 非空时只看该类目
     * @param status 非空时只看该状态
     */
    public List<ProductRow> productsByModel(long brandId, String modelNumber, Long categoryId, ProductStatus status) {
        return scanByModel(
                modelNumber,
                cursor -> products.selectList(new QueryWrapper<ProductRow>()
                        .eq("brand_id", brandId)
                        .eq("deleted_id", 0)
                        .isNotNull("model_number")
                        .eq(categoryId != null, "category_id", categoryId)
                        .eq(status != null, "status", status == null ? null : status.name())
                        .gt("id", cursor)
                        .orderByAsc("id")
                        .last("LIMIT " + MODEL_SCAN_BATCH)));
    }

    /** 按 id 游标翻页直到不满一批，保留型号规范化后相等的行。 */
    static List<ProductRow> scanByModel(
            String modelNumber, java.util.function.LongFunction<List<ProductRow>> pageAfter) {
        String model = com.yuanyuan.product.domain.catalog.ProductMatching.normalizeModel(modelNumber);
        List<ProductRow> out = new ArrayList<>();
        long cursor = 0;
        while (true) {
            List<ProductRow> page = pageAfter.apply(cursor);
            for (ProductRow p : page) {
                if (com.yuanyuan.product.domain.catalog.ProductMatching.normalizeModel(p.modelNumber)
                        .equals(model)) {
                    out.add(p);
                }
            }
            if (page.size() < MODEL_SCAN_BATCH) {
                return out;
            }
            cursor = page.getLast().id;
        }
    }

    /** 未删除的款；{@link #family} 含已删除的，供按产品回读历史数据。 */
    private ProductFamilyRow liveFamily(long id) {
        ProductFamilyRow f = family(id);
        if (f.deleted()) {
            throw new BizException(ProductError.PRODUCT_FAMILY_NOT_FOUND);
        }
        return f;
    }

    public ProductFamilyRow family(long id) {
        ProductFamilyRow f = families.selectById(id);
        if (f == null) {
            throw new BizException(ProductError.PRODUCT_FAMILY_NOT_FOUND);
        }
        return f;
    }

    private boolean hasProducts(long familyId) {
        return products.selectCount(
                        new QueryWrapper<ProductRow>().eq("family_id", familyId).eq("deleted_id", 0))
                > 0;
    }

    public PageResult<FamilyView> searchFamilies(FamilyQuery q, PageQuery page) {
        QueryWrapper<ProductFamilyRow> w = new QueryWrapper<ProductFamilyRow>()
                .eq("deleted_id", 0)
                .eq(q.categoryId() != null, "category_id", q.categoryId())
                .eq(q.brandId() != null, "brand_id", q.brandId())
                .like(!ProductSupport.blank(q.keyword()), "name", q.keyword());
        long total = families.selectCount(w);
        List<ProductFamilyRow> rows = families.selectList(w.orderByDesc("id").last(limit(page)));
        return PageResult.of(familyViews(rows), total, page);
    }

    public FamilyView getFamily(long familyId) {
        return familyViews(List.of(liveFamily(familyId))).getFirst();
    }

    private List<FamilyView> familyViews(List<ProductFamilyRow> rows) {
        Map<Long, String> brands =
                catalog.brandNames(rows.stream().map(r -> r.brandId).toList());
        Map<Long, Long> counts = new LinkedHashMap<>();
        if (!rows.isEmpty()) {
            for (ProductRow p : products.selectList(new QueryWrapper<ProductRow>()
                    .select("id", "family_id")
                    .eq("deleted_id", 0)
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
        ProductFamilyRow family = liveFamily(familyId);
        CategoryRow category = catalog.listableLeaf(family.categoryId);
        ProductSupport.require(
                !ProductSupport.blank(cmd.title()) && cmd.type() != null,
                MessageText.variant(CommonError.COMMON_INVALID_ARGUMENT, "product.productRequiredFields"));
        String gtin = Gtins.normalize(cmd.gtin());
        if (cmd.brandId() != null) {
            catalog.brand(cmd.brandId());
        }
        List<VariantAttr> variants = content.normalizeVariants(family, cmd.variantAttrs());
        content.validateRequiredAttributes(category.id, cmd.attrs(), variants);
        DataSource source = cmd.source() == null ? DataSource.PLATFORM : cmd.source();
        LocalDateTime now = support.now();
        boolean created = cmd.productId() == null;
        ProductRow p = created ? newProduct(family, source, now) : editableProduct(cmd.productId(), family, source);
        fillProduct(p, cmd, family, category, variants, gtin);
        p.updatedAt = now;
        persistProduct(p, cmd, created, source);
        content.replaceAttributes(p.id, cmd.attrs(), source);
        content.replaceMedia(p.id, cmd.media(), now);
        if (cmd.detailHtml() != null) {
            sql.upsertDetail(p.id, sanitize(cmd.detailHtml()), now);
        }
        content.snapshot(p, cmd.operatorId(), now);
        // 运营建品与审核通过的产品创建即 ACTIVE，只发 CREATED（不再另发 ACTIVATED）
        support.productChanged(
                p.id, p.familyId, created ? ProductChangeType.CREATED : ProductChangeType.EDITED, p.version);
        return p;
    }

    private ProductRow newProduct(ProductFamilyRow family, DataSource source, LocalDateTime now) {
        ProductRow p = new ProductRow();
        p.id = support.nextId();
        p.familyId = family.id;
        p.categoryId = family.categoryId;
        p.status = ProductStatus.ACTIVE.name();
        p.dataSource = source.name();
        p.version = 0;
        p.isBundle = false;
        p.createdAt = now;
        return p;
    }

    /** 编辑前置：状态可编辑、来源优先级允许覆盖（设计“字段来源优先级”）、不得换款。 */
    private ProductRow editableProduct(long productId, ProductFamilyRow family, DataSource source) {
        ProductRow p = product(productId);
        CatalogRules.requireEditable(ProductStatus.valueOf(p.status));
        CatalogRules.requireCanOverwrite(DataSource.valueOf(p.dataSource), source);
        if (!p.familyId.equals(family.id)) {
            throw new BizException(
                    ProductError.PRODUCT_ILLEGAL_STATE,
                    MessageText.variant(ProductError.PRODUCT_ILLEGAL_STATE, "productFamilyMove"));
        }
        return p;
    }

    /** 按命令填充产品内容字段；品牌、税码缺省时继承款与类目。 */
    private void fillProduct(
            ProductRow p,
            SaveProductCommand cmd,
            ProductFamilyRow family,
            CategoryRow category,
            List<VariantAttr> variants,
            String gtin) {
        p.productType = cmd.type().name();
        p.gtin = gtin;
        p.brandId = cmd.brandId() != null ? cmd.brandId() : family.brandId;
        p.modelNumber = cmd.modelNumber();
        p.title = cmd.title().trim();
        p.variantAttrs = support.write(variants);
        p.variantKey = CatalogRules.variantKey(variants);
        p.mainImage = cmd.mainImage() != null ? cmd.mainImage() : ProductContentWriter.firstImage(cmd.media());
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
    }

    /** 新建直接插入；编辑按 version 条件更新，影响 0 行即并发冲突。GTIN / 变体唯一键冲突转业务错误。 */
    private void persistProduct(ProductRow p, SaveProductCommand cmd, boolean created, DataSource source) {
        try {
            if (created) {
                products.insert(p);
                return;
            }
            int expected = cmd.version() == null ? p.version : cmd.version();
            int n = products.update(null, productUpdate(p, expected).set("data_source", source.name()));
            if (n == 0) {
                throw new BizException(ProductError.PRODUCT_VERSION_CONFLICT);
            }
            p.version = expected + 1;
            p.dataSource = source.name();
        } catch (DuplicateKeyException e) {
            throw duplicate(e);
        }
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
                            CommonError.COMMON_INVALID_ARGUMENT,
                            MessageText.variant(
                                    CommonError.COMMON_INVALID_ARGUMENT,
                                    "product.fieldNotEditable",
                                    String.valueOf(e.getKey())));
            }
        }
        p.updatedAt = now;
        int n = products.update(null, productUpdate(p, p.version));
        if (n == 0) {
            throw new BizException(ProductError.PRODUCT_VERSION_CONFLICT);
        }
        p.version = p.version + 1;
        content.snapshot(p, operatorId, now);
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

    /** 图文按白名单净化（jsoup Safelist.relaxed：常见排版、图片与表格；链接与图片只允许 http / https）。 */
    public static String sanitize(String html) {
        return org.jsoup.Jsoup.clean(html, org.jsoup.safety.Safelist.relaxed());
    }

    private static List<ValidationIssue> warnings(SaveProductCommand cmd) {
        List<ValidationIssue> out = new ArrayList<>();
        if (cmd.bulletPoints() != null
                && (cmd.bulletPoints().size() < 3 || cmd.bulletPoints().size() > 6)) {
            out.add(new ValidationIssue(
                    "bulletPoints",
                    "BULLET_POINTS_COUNT",
                    "Use 3 to 6 key features.",
                    "PRODUCT_ISSUE.BULLET_POINTS_COUNT",
                    null));
        }
        if (cmd.mainImage() == null && ProductContentWriter.firstImage(cmd.media()) == null) {
            out.add(new ValidationIssue(
                    "mainImage", "MAIN_IMAGE_MISSING", "Add a main image.", "PRODUCT_ISSUE.MAIN_IMAGE_MISSING", null));
        }
        if (cmd.type() == ProductType.GOODS && cmd.weightLb() == null) {
            out.add(new ValidationIssue(
                    "weightLb",
                    "WEIGHT_MISSING",
                    "Physical offers need the product weight before going on sale.",
                    "PRODUCT_ISSUE.WEIGHT_MISSING",
                    null));
        }
        return out;
    }

    /** 含已删除的产品：删除前卖出过的商品仍可能要召回、封禁。 */
    public ProductRow productIncludingDeleted(long id) {
        ProductRow p = products.selectById(id);
        if (p == null) {
            throw new BizException(ProductError.PRODUCT_NOT_FOUND);
        }
        return p;
    }

    /** 未删除的产品；已删除的按不存在处理。 */
    public ProductRow product(long id) {
        ProductRow p = products.selectById(id);
        if (p == null || p.deleted()) {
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

    /**
     * 标记产品已删除（变更 iteration-5 #1054，由 {@link com.yuanyuan.product.application.offer.OfferDeletionService} 在处理完 offer 后调用）：
     * 状态置停产，搜索、站点地图等按停产移除；款下没有其他产品时款一并删除。
     */
    @Transactional
    public void markDeleted(ProductRow p, long operatorId) {
        LocalDateTime now = support.now();
        int n = products.update(
                null,
                new UpdateWrapper<ProductRow>()
                        .eq("id", p.id)
                        .eq("version", p.version)
                        .eq("deleted_id", 0)
                        .set("deleted_id", p.id)
                        .set("status", ProductStatus.RETIRED.name())
                        .set("status_reason", "DELETED")
                        .set("version", p.version + 1)
                        .set("updated_at", now));
        if (n == 0) {
            throw new BizException(ProductError.PRODUCT_VERSION_CONFLICT);
        }
        p.deletedId = p.id;
        p.status = ProductStatus.RETIRED.name();
        p.statusReason = "DELETED";
        p.version = p.version + 1;
        p.updatedAt = now;
        content.snapshot(p, operatorId, now);
        if (!hasProducts(p.familyId)) {
            families.update(
                    null,
                    new UpdateWrapper<ProductFamilyRow>()
                            .eq("id", p.familyId)
                            .eq("deleted_id", 0)
                            .set("deleted_id", p.familyId)
                            .set("updated_at", now));
        }
        support.productChanged(p.id, p.familyId, ProductChangeType.RETIRED, p.version);
    }

    @Transactional
    public void blockProduct(long productId, String reason, long operatorId) {
        block(productId, reason, operatorId, null);
    }

    /** 召回单封禁：交易按 ProductRecallOpened 处理在途订单，不再按单纯封禁处理（变更 iteration-5 #181）。 */
    @Transactional
    public void blockForRecall(long productId, String reason, long operatorId) {
        block(productId, reason, operatorId, ProductChanged.SOURCE_RECALL);
    }

    private void block(long productId, String reason, long operatorId, String source) {
        ProductSupport.require(
                !ProductSupport.blank(reason),
                MessageText.variant(CommonError.COMMON_INVALID_ARGUMENT, "product.reasonRequired"));
        ProductRow p = productIncludingDeleted(productId);
        ProductStatus to = CatalogRules.block(ProductStatus.valueOf(p.status));
        changeStatus(p, to, reason, operatorId);
        shelf.banAllOfProduct(productId, "PRODUCT_BLOCKED:" + reason, operatorId);
        support.productBlocked(p.id, p.familyId, p.version, source);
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
        content.snapshot(p, operatorId, now);
    }

    // ---------- 查询 ----------

    public PageResult<ProductSummaryView> searchProducts(ProductQuery q, PageQuery page) {
        QueryWrapper<ProductRow> w = new QueryWrapper<ProductRow>()
                .eq("deleted_id", 0)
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
                attributeViews.attrValuesOf(p.id),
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

    /** 展示用规格属性，见 {@link ProductAttributeViews#attrDisplays}。 */
    public List<com.yuanyuan.product.api.AttrDisplay> attrDisplays(ProductRow p) {
        return attributeViews.attrDisplays(p);
    }

    /** 一个产品的展示属性与搜索属性。 */
    public record IndexAttrs(
            List<com.yuanyuan.product.api.AttrDisplay> displays,
            List<com.yuanyuan.product.api.OfferInternalApi.IndexAttrValue> searchable) {}

    /** 一批产品的展示属性与搜索属性，见 {@link ProductAttributeViews#indexAttrs}。 */
    public Map<Long, IndexAttrs> indexAttrs(java.util.Collection<ProductRow> products) {
        return attributeViews.indexAttrs(products);
    }

    /** 搜索索引用属性值，见 {@link ProductAttributeViews#searchableAttrValues}。 */
    public List<com.yuanyuan.product.api.OfferInternalApi.IndexAttrValue> searchableAttrValues(ProductRow p) {
        return attributeViews.searchableAttrValues(p);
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
        return products.selectList(new QueryWrapper<ProductRow>()
                .eq("family_id", familyId)
                .eq("deleted_id", 0)
                .orderByAsc("id"));
    }

    static String limit(PageQuery page) {
        return "LIMIT " + page.size() + " OFFSET " + page.offset();
    }
}
