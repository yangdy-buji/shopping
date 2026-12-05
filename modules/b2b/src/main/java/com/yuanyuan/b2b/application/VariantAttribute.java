package com.yuanyuan.b2b.application;

import com.yuanyuan.product.api.AttributeType;
import com.yuanyuan.product.api.CatalogAdminApi;
import com.yuanyuan.product.api.CatalogAdminApi.AttributeValueView;
import com.yuanyuan.product.api.CatalogAdminApi.AttributeView;
import com.yuanyuan.product.api.InputType;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.springframework.stereotype.Component;

/**
 * B2B 一款多变体用的变体维度：产品库属性 {@code b2b_variant}（「款式」，VARIANT、单选），取值是各变体的英文款名（全局共用，
 * 只增不删）。须在调用方的事务里用；并发建同一个取值时后到的撞唯一键整个事务回滚（导入每个商品一个事务，重跑即可）。
 */
@Component
class VariantAttribute {

    static final String CODE = "b2b_variant";
    static final String NAME = "款式";

    private final CatalogAdminApi catalog;

    VariantAttribute(CatalogAdminApi catalog) {
        this.catalog = catalog;
    }

    /** 属性 id；没有就建。 */
    long attributeId() {
        return find().map(AttributeView::attributeId)
                .orElseGet(() -> catalog.saveAttribute(new CatalogAdminApi.SaveAttributeCommand(
                        null, CODE, NAME, AttributeType.VARIANT, InputType.SINGLE, null, List.of())));
    }

    /** 款名 → 取值 id；没有的取值追加（已有的一个不少）。 */
    Map<String, Long> valueIds(Collection<String> names) {
        long id = attributeId();
        AttributeView a = find().orElseThrow();
        Map<String, Long> have = index(a.values());
        List<String> missing =
                names.stream().filter(n -> !have.containsKey(n)).distinct().toList();
        if (!missing.isEmpty()) {
            LinkedHashSet<String> all = new LinkedHashSet<>();
            a.values().stream()
                    .sorted(java.util.Comparator.comparingInt(AttributeValueView::sort))
                    .forEach(v -> all.add(v.value()));
            all.addAll(missing);
            catalog.saveAttribute(new CatalogAdminApi.SaveAttributeCommand(
                    id, CODE, a.name(), AttributeType.VARIANT, InputType.SINGLE, a.unit(), new ArrayList<>(all)));
            have.putAll(index(find().orElseThrow().values()));
        }
        Map<String, Long> out = new HashMap<>();
        for (String n : names) {
            out.put(n, have.get(n));
        }
        return out;
    }

    /** 该款是否以这个属性为变体维度。 */
    boolean familyUses(long familyId, long attributeId) {
        return catalog.getFamily(familyId).variantAttrIds().contains(attributeId);
    }

    private Optional<AttributeView> find() {
        return catalog.listAttributes().stream()
                .filter(a -> CODE.equals(a.code()))
                .findFirst();
    }

    private static Map<String, Long> index(List<AttributeValueView> values) {
        Map<String, Long> m = new HashMap<>();
        values.forEach(v -> m.put(v.value(), v.valueId()));
        return m;
    }
}
