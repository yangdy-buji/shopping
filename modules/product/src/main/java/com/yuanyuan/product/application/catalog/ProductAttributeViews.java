package com.yuanyuan.product.application.catalog;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.yuanyuan.product.api.AttrValue;
import com.yuanyuan.product.infrastructure.catalog.AttributeRow;
import com.yuanyuan.product.infrastructure.catalog.CategoryAttributeRow;
import com.yuanyuan.product.infrastructure.catalog.ProductAttributeValueMapper;
import com.yuanyuan.product.infrastructure.catalog.ProductAttributeValueRow;
import com.yuanyuan.product.infrastructure.catalog.ProductRow;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import org.springframework.stereotype.Component;

/**
 * 产品规格属性的读视图：后台编辑用的 AttrValue、买家展示用的 AttrDisplay、搜索索引用的 IndexAttrValue。
 * 从 {@link ProductLibraryService} 拆出（2026-11-02 review 跟进 D），只读、不开事务。
 */
@Component
class ProductAttributeViews {

    private final ProductAttributeValueMapper attrValues;
    private final CategoryService catalog;

    ProductAttributeViews(ProductAttributeValueMapper attrValues, CategoryService catalog) {
        this.attrValues = attrValues;
        this.catalog = catalog;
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
}
