package com.yuanyuan.product.application.catalog;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.yuanyuan.common.BizException;
import com.yuanyuan.common.CommonError;
import com.yuanyuan.common.i18n.MessageText;
import com.yuanyuan.product.api.AttrValue;
import com.yuanyuan.product.api.DataSource;
import com.yuanyuan.product.api.MediaInput;
import com.yuanyuan.product.api.ProductError;
import com.yuanyuan.product.api.VariantAttr;
import com.yuanyuan.product.application.ProductSupport;
import com.yuanyuan.product.infrastructure.catalog.AttributeRow;
import com.yuanyuan.product.infrastructure.catalog.CategoryAttributeRow;
import com.yuanyuan.product.infrastructure.catalog.ProductAttributeValueMapper;
import com.yuanyuan.product.infrastructure.catalog.ProductAttributeValueRow;
import com.yuanyuan.product.infrastructure.catalog.ProductFamilyRow;
import com.yuanyuan.product.infrastructure.catalog.ProductMediaMapper;
import com.yuanyuan.product.infrastructure.catalog.ProductMediaRow;
import com.yuanyuan.product.infrastructure.catalog.ProductRow;
import com.yuanyuan.product.infrastructure.catalog.ProductVersionMapper;
import com.yuanyuan.product.infrastructure.catalog.ProductVersionRow;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import org.springframework.stereotype.Component;

/**
 * 产品内容写入：变体与必填属性校验、规格属性 / 媒体整体替换、版本快照。
 * 从 {@link ProductLibraryService} 拆出（2026-11-02 review 跟进 D）；本类不开事务，
 * 只在门面类的事务内被调用，事务边界仍在 ProductLibraryService。
 */
@Component
class ProductContentWriter {

    private final ProductAttributeValueMapper attrValues;
    private final ProductMediaMapper media;
    private final ProductVersionMapper versions;
    private final CategoryService catalog;
    private final ProductSupport support;

    ProductContentWriter(
            ProductAttributeValueMapper attrValues,
            ProductMediaMapper media,
            ProductVersionMapper versions,
            CategoryService catalog,
            ProductSupport support) {
        this.attrValues = attrValues;
        this.media = media;
        this.versions = versions;
        this.catalog = catalog;
        this.support = support;
    }

    /** 变体维度必须与款一致：每个维度一个取值，取值来自该属性的可选值。 */
    List<VariantAttr> normalizeVariants(ProductFamilyRow family, List<VariantAttr> input) {
        List<Long> dims = support.readList(family.variantAttrIds, ProductLibraryService.LONGS);
        List<VariantAttr> list = input == null ? List.of() : input;
        Map<Long, VariantAttr> byAttr =
                list.stream().collect(Collectors.toMap(VariantAttr::attrId, v -> v, (a, b) -> b));
        if (!byAttr.keySet().equals(new HashSet<>(dims))) {
            throw new BizException(
                    CommonError.COMMON_INVALID_ARGUMENT,
                    MessageText.variant(CommonError.COMMON_INVALID_ARGUMENT, "product.variantValuesMismatch"));
        }
        Map<Long, Map<Long, String>> names = catalog.valueNames(dims);
        List<VariantAttr> out = new ArrayList<>();
        for (Long d : dims) {
            VariantAttr v = byAttr.get(d);
            String name = names.getOrDefault(d, Map.of()).get(v.valueId());
            if (name == null) {
                throw new BizException(
                        CommonError.COMMON_INVALID_ARGUMENT,
                        MessageText.variant(CommonError.COMMON_INVALID_ARGUMENT, "product.unknownVariantValue"));
            }
            out.add(new VariantAttr(d, v.valueId(), name));
        }
        return out;
    }

    void validateRequiredAttributes(long categoryId, List<AttrValue> attrs, List<VariantAttr> variants) {
        Set<Long> present = new HashSet<>();
        if (attrs != null) {
            attrs.stream().filter(ProductContentWriter::hasValue).forEach(a -> present.add(a.attrId()));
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

    void replaceAttributes(long productId, List<AttrValue> attrs, DataSource source) {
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

    void replaceMedia(long productId, List<MediaInput> list, LocalDateTime now) {
        if (list == null) {
            return;
        }
        media.delete(new QueryWrapper<ProductMediaRow>().eq("product_id", productId));
        int sort = 0;
        for (MediaInput m : list) {
            ProductSupport.require(
                    !ProductSupport.blank(m.url()),
                    MessageText.variant(CommonError.COMMON_INVALID_ARGUMENT, "product.mediaUrlRequired"));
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

    static String firstImage(List<MediaInput> list) {
        return list == null
                ? null
                : list.stream()
                        .filter(m -> m.mediaType() == null || "IMAGE".equals(m.mediaType()))
                        .map(MediaInput::url)
                        .findFirst()
                        .orElse(null);
    }

    /** 产品每次变更写一条 product_version 快照（与业务同事务）。 */
    void snapshot(ProductRow p, long operatorId, LocalDateTime now) {
        ProductVersionRow v = new ProductVersionRow();
        v.id = support.nextId();
        v.productId = p.id;
        v.version = p.version;
        v.content = support.write(p);
        v.operatorId = operatorId;
        v.createdAt = now;
        versions.insert(v);
    }
}
