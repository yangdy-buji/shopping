package com.yuanyuan.product.application.catalog;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper;
import com.yuanyuan.common.BizException;
import com.yuanyuan.common.CommonError;
import com.yuanyuan.common.i18n.MessageText;
import com.yuanyuan.common.site.SiteContext;
import com.yuanyuan.product.api.AttributeType;
import com.yuanyuan.product.api.CatalogAdminApi.AttributeValueView;
import com.yuanyuan.product.api.CatalogAdminApi.AttributeView;
import com.yuanyuan.product.api.CatalogAdminApi.BrandView;
import com.yuanyuan.product.api.CatalogAdminApi.CategoryAttrItem;
import com.yuanyuan.product.api.CatalogAdminApi.CategoryNode;
import com.yuanyuan.product.api.CatalogAdminApi.SaveAttributeCommand;
import com.yuanyuan.product.api.CatalogAdminApi.SaveBrandCommand;
import com.yuanyuan.product.api.CatalogAdminApi.SaveCategoryCommand;
import com.yuanyuan.product.api.InputType;
import com.yuanyuan.product.api.OfferSellerApi.CategoryTemplateView;
import com.yuanyuan.product.api.OfferSellerApi.TemplateAttr;
import com.yuanyuan.product.api.ProductError;
import com.yuanyuan.product.api.RestrictedType;
import com.yuanyuan.product.api.ReturnPolicy;
import com.yuanyuan.product.api.ShipRestriction;
import com.yuanyuan.product.application.ProductSupport;
import com.yuanyuan.product.domain.catalog.CatalogRules;
import com.yuanyuan.product.domain.listing.ListingCatalog;
import com.yuanyuan.product.infrastructure.catalog.AttributeMapper;
import com.yuanyuan.product.infrastructure.catalog.AttributeRow;
import com.yuanyuan.product.infrastructure.catalog.AttributeValueMapper;
import com.yuanyuan.product.infrastructure.catalog.AttributeValueRow;
import com.yuanyuan.product.infrastructure.catalog.BrandMapper;
import com.yuanyuan.product.infrastructure.catalog.BrandRow;
import com.yuanyuan.product.infrastructure.catalog.CatalogSqlMapper;
import com.yuanyuan.product.infrastructure.catalog.CategoryAttributeMapper;
import com.yuanyuan.product.infrastructure.catalog.CategoryAttributeRow;
import com.yuanyuan.product.infrastructure.catalog.CategoryMapper;
import com.yuanyuan.product.infrastructure.catalog.CategoryRow;
import com.yuanyuan.product.infrastructure.catalog.ProductFamilyMapper;
import com.yuanyuan.product.infrastructure.catalog.ProductFamilyRow;
import com.yuanyuan.product.infrastructure.catalog.ProductMapper;
import com.yuanyuan.product.infrastructure.catalog.ProductRow;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.core.type.TypeReference;

/** 后台类目、属性与类目模板、品牌（前台类目见 {@link FrontendCategoryService}）。 */
@Service
public class CategoryService {

    private static final TypeReference<List<String>> STRINGS = new TypeReference<>() {};

    private final CategoryMapper categories;
    private final AttributeMapper attributes;
    private final AttributeValueMapper values;
    private final CategoryAttributeMapper templates;
    private final BrandMapper brands;
    private final ProductFamilyMapper families;
    private final ProductMapper products;
    private final CatalogSqlMapper sql;
    private final ProductSupport support;

    CategoryService(
            CategoryMapper categories,
            AttributeMapper attributes,
            AttributeValueMapper values,
            CategoryAttributeMapper templates,
            BrandMapper brands,
            ProductFamilyMapper families,
            ProductMapper products,
            CatalogSqlMapper sql,
            ProductSupport support) {
        this.categories = categories;
        this.attributes = attributes;
        this.values = values;
        this.templates = templates;
        this.brands = brands;
        this.families = families;
        this.products = products;
        this.sql = sql;
        this.support = support;
    }

    // ---------- 类目 ----------

    @Transactional
    public long saveCategory(SaveCategoryCommand cmd) {
        ProductSupport.require(
                !ProductSupport.blank(cmd.name()),
                MessageText.variant(CommonError.COMMON_INVALID_ARGUMENT, "product.categoryNameRequired"));
        ProductSupport.require(
                cmd.defaultReturnPolicy() == null || cmd.defaultReturnPolicy().qualityHoursValid(),
                MessageText.variant(CommonError.COMMON_INVALID_ARGUMENT, "product.qualityHours"));
        ProductSupport.require(
                cmd.defaultReturnPolicy() == null
                        || !SiteContext.chinaSite()
                        || cmd.defaultReturnPolicy().meetsChinaMinDays(),
                MessageText.variant(CommonError.COMMON_INVALID_ARGUMENT, "product.returnDaysMin"));
        LocalDateTime now = support.now();
        CategoryRow parent = null;
        if (cmd.parentId() != 0) {
            parent = category(cmd.parentId());
        }
        CategoryRow c;
        if (cmd.categoryId() == null) {
            c = new CategoryRow();
            c.id = support.nextId();
            c.parentId = cmd.parentId();
            c.level = parent == null ? 1 : CatalogRules.childLevel(parent.level);
            c.path = (parent == null ? "/" : parent.path) + c.id + "/";
            c.isLeaf = true;
            c.status = "ENABLED";
            c.deleted = false;
            c.version = 0;
            c.createdAt = now;
        } else {
            c = category(cmd.categoryId());
            if (c.parentId != cmd.parentId()) {
                // 一期不支持移动类目（path 与已挂产品的类目路径会失效）
                throw new BizException(
                        ProductError.PRODUCT_ILLEGAL_STATE,
                        MessageText.variant(ProductError.PRODUCT_ILLEGAL_STATE, "categoryMove"));
            }
        }
        c.name = cmd.name().trim();
        c.sort = cmd.sort();
        c.taxCode = cmd.taxCode();
        c.defaultReturnPolicy = support.write(cmd.defaultReturnPolicy());
        c.defaultHandlingDays = cmd.defaultHandlingDays();
        c.complianceFlags = support.write(cmd.complianceFlags());
        c.shipRestriction = support.write(cmd.shipRestriction());
        c.restrictedType =
                cmd.restrictedType() == null ? null : cmd.restrictedType().name();
        c.updatedAt = now;
        if (cmd.categoryId() == null) {
            if (parent != null && Boolean.TRUE.equals(parent.isLeaf)) {
                // 父类目变为非叶子：已挂产品或模板的不允许
                if (hasFamilies(parent.id)) {
                    throw new BizException(ProductError.PRODUCT_CATEGORY_IN_USE);
                }
                categories.update(
                        null,
                        new UpdateWrapper<CategoryRow>()
                                .eq("id", parent.id)
                                .set("is_leaf", false)
                                .set("updated_at", now));
            }
            categories.insert(c);
        } else {
            categories.updateById(c);
        }
        return c.id;
    }

    @Transactional
    public void disableCategory(long categoryId) {
        CategoryRow c = category(categoryId);
        categories.update(
                null,
                new UpdateWrapper<CategoryRow>()
                        .likeRight("path", c.path)
                        .set("status", "DISABLED")
                        .set("updated_at", support.now()));
    }

    /**
     * 删除类目（变更 iteration-5 #1054）：有子类目或还有未删除产品的拒绝；没有产品的空款随类目删除，前台类目对它的绑定解除。
     * 父类目没有其他子类目时变回叶子（可以重新挂产品）。已删除的类目行保留，历史产品的类目路径仍可读。
     */
    @Transactional
    public void deleteCategory(long categoryId) {
        CategoryRow c = category(categoryId);
        if (hasChildren(categoryId)) {
            throw new BizException(ProductError.PRODUCT_CATEGORY_HAS_CHILDREN);
        }
        if (hasProducts(List.of(categoryId))) {
            throw new BizException(
                    ProductError.PRODUCT_CATEGORY_IN_USE,
                    MessageText.variant(ProductError.PRODUCT_CATEGORY_IN_USE, "delete"));
        }
        LocalDateTime now = support.now();
        families.update(
                null,
                new UpdateWrapper<ProductFamilyRow>()
                        .eq("category_id", categoryId)
                        .eq("deleted_id", 0)
                        .setSql("deleted_id = id")
                        .set("updated_at", now));
        sql.clearCategoryBindings(categoryId);
        categories.update(
                null,
                new UpdateWrapper<CategoryRow>()
                        .eq("id", categoryId)
                        .set("deleted", true)
                        .set("status", "DISABLED")
                        .set("updated_at", now));
        if (c.parentId != 0 && !hasChildren(c.parentId)) {
            categories.update(
                    null,
                    new UpdateWrapper<CategoryRow>()
                            .eq("id", c.parentId)
                            .set("is_leaf", true)
                            .set("updated_at", now));
        }
    }

    private boolean hasChildren(long categoryId) {
        return categories.selectCount(new QueryWrapper<CategoryRow>()
                        .eq("parent_id", categoryId)
                        .eq("deleted", false))
                > 0;
    }

    /** 这些类目下是否还有未删除的产品。 */
    boolean hasProducts(List<Long> categoryIds) {
        return !categoryIds.isEmpty()
                && products.selectCount(new QueryWrapper<ProductRow>()
                                .in("category_id", categoryIds)
                                .eq("deleted_id", 0))
                        > 0;
    }

    public List<CategoryNode> getCategoryTree() {
        List<CategoryRow> all = categories.selectList(
                new QueryWrapper<CategoryRow>().eq("deleted", false).orderByAsc("sort", "id"));
        Map<Long, List<CategoryRow>> byParent = all.stream().collect(Collectors.groupingBy(r -> r.parentId));
        return categoryNodes(0L, byParent);
    }

    private List<CategoryNode> categoryNodes(long parentId, Map<Long, List<CategoryRow>> byParent) {
        return byParent.getOrDefault(parentId, List.of()).stream()
                .map(r -> new CategoryNode(
                        r.id,
                        r.parentId,
                        r.level,
                        r.path,
                        r.name,
                        Boolean.TRUE.equals(r.isLeaf),
                        r.sort,
                        r.status,
                        r.taxCode,
                        support.read(r.defaultReturnPolicy, ReturnPolicy.class),
                        r.defaultHandlingDays,
                        support.readList(r.complianceFlags, STRINGS),
                        support.read(r.shipRestriction, ShipRestriction.class),
                        r.restrictedType == null ? null : RestrictedType.valueOf(r.restrictedType),
                        categoryNodes(r.id, byParent)))
                .toList();
    }

    public CategoryRow category(long id) {
        CategoryRow c = categories.selectById(id);
        if (c == null || Boolean.TRUE.equals(c.deleted)) {
            throw new BizException(ProductError.PRODUCT_CATEGORY_NOT_FOUND);
        }
        return c;
    }

    /** 含已删除的类目：历史产品（已删除的商品）重建索引视图时仍要读到类目。 */
    public CategoryRow categoryIncludingDeleted(long id) {
        CategoryRow c = categories.selectById(id);
        if (c == null) {
            throw new BizException(ProductError.PRODUCT_CATEGORY_NOT_FOUND);
        }
        return c;
    }

    /** 发品可用的类目：叶子、启用、非一期不售品类。 */
    public CategoryRow listableLeaf(long id) {
        CategoryRow c = category(id);
        if (!Boolean.TRUE.equals(c.isLeaf)) {
            throw new BizException(ProductError.PRODUCT_CATEGORY_NOT_LEAF);
        }
        if (!"ENABLED".equals(c.status)) {
            throw new BizException(ProductError.PRODUCT_CATEGORY_DISABLED);
        }
        if (ListingCatalog.notAllowed(c.restrictedType)) {
            throw new BizException(ProductError.PRODUCT_CATEGORY_NOT_ALLOWED);
        }
        return c;
    }

    /** 根到该类目的路径（id 与名称）。 */
    public List<CategoryRow> pathOf(CategoryRow leaf) {
        List<Long> ids = new ArrayList<>();
        for (String part : leaf.path.split("/")) {
            if (!part.isEmpty()) {
                ids.add(Long.parseLong(part));
            }
        }
        Map<Long, CategoryRow> byId =
                categories.selectByIds(ids).stream().collect(Collectors.toMap(r -> r.id, Function.identity()));
        return ids.stream().map(byId::get).filter(Objects::nonNull).toList();
    }

    private boolean hasFamilies(long categoryId) {
        return families.selectCount(new QueryWrapper<ProductFamilyRow>()
                        .eq("category_id", categoryId)
                        .eq("deleted_id", 0))
                > 0;
    }

    // ---------- 属性与模板 ----------

    @Transactional
    public long saveAttribute(SaveAttributeCommand cmd) {
        ProductSupport.require(
                !ProductSupport.blank(cmd.code()) && cmd.code().matches("[a-z][a-z0-9_]{1,63}"),
                MessageText.variant(CommonError.COMMON_INVALID_ARGUMENT, "product.attributeCodeFormat"));
        ProductSupport.require(
                !ProductSupport.blank(cmd.name()) && cmd.type() != null && cmd.inputType() != null,
                MessageText.variant(CommonError.COMMON_INVALID_ARGUMENT, "product.attributeRequired"));
        LocalDateTime now = support.now();
        AttributeRow a;
        if (cmd.attributeId() == null) {
            a = new AttributeRow();
            a.id = support.nextId();
            a.deleted = false;
            a.createdAt = now;
        } else {
            a = attributes.selectById(cmd.attributeId());
            if (a == null) {
                throw new BizException(ProductError.PRODUCT_ATTRIBUTE_NOT_FOUND);
            }
            if (!a.code.equals(cmd.code())) {
                // code 被发品规范引用，创建后不可修改
                throw new BizException(
                        ProductError.PRODUCT_ILLEGAL_STATE,
                        MessageText.variant(ProductError.PRODUCT_ILLEGAL_STATE, "attributeCodeImmutable"));
            }
        }
        a.code = cmd.code();
        a.name = cmd.name().trim();
        a.type = cmd.type().name();
        a.inputType = cmd.inputType().name();
        a.unit = cmd.unit();
        a.updatedAt = now;
        try {
            if (cmd.attributeId() == null) {
                attributes.insert(a);
            } else {
                attributes.updateById(a);
            }
        } catch (DuplicateKeyException e) {
            throw new BizException(ProductError.PRODUCT_ATTRIBUTE_CODE_TAKEN);
        }
        syncValues(a.id, cmd.values(), now);
        return a.id;
    }

    /** 可选值只增不删（已被产品引用）；不在新列表里的标记 deleted。 */
    private void syncValues(long attributeId, List<String> wanted, LocalDateTime now) {
        if (wanted == null) {
            return;
        }
        List<AttributeValueRow> existing =
                values.selectList(new QueryWrapper<AttributeValueRow>().eq("attribute_id", attributeId));
        Map<String, AttributeValueRow> byValue =
                existing.stream().collect(Collectors.toMap(v -> v.value, Function.identity()));
        Set<String> keep = new LinkedHashSet<>();
        int sort = 0;
        for (String raw : wanted) {
            if (raw == null || raw.isBlank()) {
                continue;
            }
            String v = raw.trim();
            keep.add(v);
            AttributeValueRow row = byValue.get(v);
            if (row == null) {
                row = new AttributeValueRow();
                row.id = support.nextId();
                row.attributeId = attributeId;
                row.value = v;
                row.sort = sort;
                row.deleted = false;
                row.createdAt = now;
                row.updatedAt = now;
                values.insert(row);
            } else {
                row.sort = sort;
                row.deleted = false;
                row.updatedAt = now;
                values.updateById(row);
            }
            sort++;
        }
        for (AttributeValueRow row : existing) {
            if (!keep.contains(row.value) && !Boolean.TRUE.equals(row.deleted)) {
                row.deleted = true;
                row.updatedAt = now;
                values.updateById(row);
            }
        }
    }

    public List<AttributeView> listAttributes() {
        List<AttributeRow> all = attributes.selectList(
                new QueryWrapper<AttributeRow>().eq("deleted", false).orderByAsc("code"));
        Map<Long, List<AttributeValueView>> vals =
                valuesOf(all.stream().map(a -> a.id).toList());
        return all.stream().map(a -> attributeView(a, vals)).toList();
    }

    public Map<Long, AttributeRow> attributesById(java.util.Collection<Long> ids) {
        if (ids.isEmpty()) {
            return Map.of();
        }
        return attributes.selectByIds(ids).stream().collect(Collectors.toMap(a -> a.id, Function.identity()));
    }

    /** attrId → (valueId → value)，含已删除的值（历史产品仍可展示）。 */
    public Map<Long, Map<Long, String>> valueNames(java.util.Collection<Long> attributeIds) {
        if (attributeIds.isEmpty()) {
            return Map.of();
        }
        Map<Long, Map<Long, String>> out = new HashMap<>();
        for (AttributeValueRow v :
                values.selectList(new QueryWrapper<AttributeValueRow>().in("attribute_id", attributeIds))) {
            out.computeIfAbsent(v.attributeId, k -> new HashMap<>()).put(v.id, v.value);
        }
        return out;
    }

    private Map<Long, List<AttributeValueView>> valuesOf(List<Long> attributeIds) {
        if (attributeIds.isEmpty()) {
            return Map.of();
        }
        return values
                .selectList(new QueryWrapper<AttributeValueRow>()
                        .in("attribute_id", attributeIds)
                        .eq("deleted", false)
                        .orderByAsc("sort"))
                .stream()
                .collect(Collectors.groupingBy(
                        v -> v.attributeId,
                        Collectors.mapping(v -> new AttributeValueView(v.id, v.value, v.sort), Collectors.toList())));
    }

    private static AttributeView attributeView(AttributeRow a, Map<Long, List<AttributeValueView>> vals) {
        return new AttributeView(
                a.id,
                a.code,
                a.name,
                AttributeType.valueOf(a.type),
                InputType.valueOf(a.inputType),
                a.unit,
                vals.getOrDefault(a.id, List.of()));
    }

    @Transactional
    public void saveCategoryTemplate(long categoryId, List<CategoryAttrItem> items) {
        CategoryRow c = category(categoryId);
        if (!Boolean.TRUE.equals(c.isLeaf)) {
            throw new BizException(ProductError.PRODUCT_CATEGORY_NOT_LEAF);
        }
        List<CategoryAttrItem> list = items == null ? List.of() : items;
        Set<Long> attrIds = list.stream().map(CategoryAttrItem::attributeId).collect(Collectors.toSet());
        if (attributesById(attrIds).size() != attrIds.size()) {
            throw new BizException(ProductError.PRODUCT_ATTRIBUTE_NOT_FOUND);
        }
        templates.delete(new QueryWrapper<CategoryAttributeRow>().eq("category_id", categoryId));
        LocalDateTime now = support.now();
        for (CategoryAttrItem i : list) {
            CategoryAttributeRow r = new CategoryAttributeRow();
            r.id = support.nextId();
            r.categoryId = categoryId;
            r.attributeId = i.attributeId();
            r.required = i.required();
            r.searchable = i.searchable();
            r.sort = i.sort();
            r.createdAt = now;
            r.updatedAt = now;
            templates.insert(r);
        }
    }

    public CategoryTemplateView getCategoryTemplate(long categoryId) {
        CategoryRow c = category(categoryId);
        List<CategoryAttributeRow> rows = templates.selectList(new QueryWrapper<CategoryAttributeRow>()
                .eq("category_id", categoryId)
                .orderByAsc("sort"));
        Map<Long, AttributeRow> attrs =
                attributesById(rows.stream().map(r -> r.attributeId).toList());
        Map<Long, List<AttributeValueView>> vals = valuesOf(List.copyOf(attrs.keySet()));
        String path = pathOf(c).stream().map(r -> r.name).collect(Collectors.joining(" > "));
        List<TemplateAttr> out = rows.stream()
                .filter(r -> attrs.containsKey(r.attributeId))
                .map(r -> {
                    AttributeRow a = attrs.get(r.attributeId);
                    return new TemplateAttr(
                            a.id,
                            a.code,
                            a.name,
                            AttributeType.valueOf(a.type),
                            InputType.valueOf(a.inputType),
                            a.unit,
                            Boolean.TRUE.equals(r.required),
                            Boolean.TRUE.equals(r.searchable),
                            r.sort,
                            vals.getOrDefault(a.id, List.of()));
                })
                .toList();
        return new CategoryTemplateView(
                c.id,
                path,
                Boolean.TRUE.equals(c.isLeaf),
                c.restrictedType == null ? null : RestrictedType.valueOf(c.restrictedType),
                out);
    }

    /** 模板中的属性 id → 是否可搜索。 */
    public Map<Long, CategoryAttributeRow> templateOf(long categoryId) {
        return templates.selectList(new QueryWrapper<CategoryAttributeRow>().eq("category_id", categoryId)).stream()
                .collect(Collectors.toMap(r -> r.attributeId, Function.identity()));
    }

    // ---------- 品牌 ----------

    @Transactional
    public long saveBrand(SaveBrandCommand cmd) {
        ProductSupport.require(
                !ProductSupport.blank(cmd.name()),
                MessageText.variant(CommonError.COMMON_INVALID_ARGUMENT, "product.brandNameRequired"));
        LocalDateTime now = support.now();
        BrandRow b;
        if (cmd.brandId() == null) {
            b = new BrandRow();
            b.id = support.nextId();
            b.deleted = false;
            b.createdAt = now;
        } else {
            b = brand(cmd.brandId());
        }
        b.name = cmd.name().trim();
        b.logo = cmd.logo();
        b.status = cmd.enabled() ? "ENABLED" : "DISABLED";
        b.updatedAt = now;
        try {
            if (cmd.brandId() == null) {
                brands.insert(b);
            } else {
                brands.updateById(b);
            }
        } catch (DuplicateKeyException e) {
            throw new BizException(ProductError.PRODUCT_BRAND_NAME_TAKEN);
        }
        return b.id;
    }

    public BrandRow brand(long id) {
        BrandRow b = brands.selectById(id);
        if (b == null || Boolean.TRUE.equals(b.deleted)) {
            throw new BizException(ProductError.PRODUCT_BRAND_NOT_FOUND);
        }
        return b;
    }

    public List<BrandView> listBrands() {
        return brands
                .selectList(new QueryWrapper<BrandRow>().eq("deleted", false).orderByAsc("name"))
                .stream()
                .map(b -> new BrandView(b.id, b.name, b.logo, b.status))
                .toList();
    }

    public Map<Long, String> brandNames(java.util.Collection<Long> ids) {
        // 返回可变 HashMap：调用方会用可能为空的 brandId 取值（不可变 Map 的 get(null) 抛 NPE）
        Map<Long, String> out = new HashMap<>();
        List<Long> list = ids.stream().filter(Objects::nonNull).distinct().toList();
        if (!list.isEmpty()) {
            brands.selectByIds(list).forEach(b -> out.put(b.id, b.name));
        }
        return out;
    }
}
