package com.yuanyuan.product.domain.offer;

import com.yuanyuan.config.api.ExtDefinitionView;
import com.yuanyuan.product.api.Compliance;
import com.yuanyuan.product.api.EntityTagApi.TagRuleCondition;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;

/**
 * 标签物化与规则匹配（专题“模型扩展与打标”§5、§6）：纯函数。到期与定义已 RETIRED 的实例不生效；能力拒绝优先（产品标与 offer 标取并集，商家标不能覆盖平台标）。
 */
public final class TagMaterializer {

    private TagMaterializer() {}

    public record Instance(String code, String value, Instant expireAt) {}

    /** 生效的 {code: value}，按 code 排序保证物化结果确定。 */
    public static Map<String, String> effective(
            List<Instance> instances, Map<String, ExtDefinitionView> defs, Instant now) {
        Map<String, String> out = new TreeMap<>();
        for (Instance i : instances) {
            ExtDefinitionView d = defs.get(i.code());
            if (d != null
                    && d.effective()
                    && (i.expireAt() == null || i.expireAt().isAfter(now))) {
                out.put(i.code(), i.value() == null ? "" : i.value());
            }
        }
        return out;
    }

    /** offer 的能力位图：产品标 ∪ offer 标，只要有一个声明拒绝即拒绝。 */
    public static long capFlags(
            Map<String, String> offerTags, Map<String, String> productTags, Map<String, ExtDefinitionView> defs) {
        long mask = 0;
        for (Map<String, String> tags : List.of(offerTags, productTags)) {
            for (String code : tags.keySet()) {
                ExtDefinitionView d = defs.get(code);
                if (d != null) {
                    mask |= d.denyMask();
                }
            }
        }
        return mask;
    }

    /** 商品视图的生效标签：同一 code offer 覆盖 product。 */
    public static Map<String, Object> merge(Map<String, String> productTags, Map<String, String> offerTags) {
        Map<String, Object> out = new LinkedHashMap<>();
        if (productTags != null) {
            out.putAll(productTags);
        }
        if (offerTags != null) {
            out.putAll(offerTags);
        }
        return out;
    }

    /** 规则条件：不同种类之间取交集，同种之内取并集；三种都为空视为不匹配（防止误配空规则给全部商品打标）。 */
    public static boolean matches(TagRuleCondition c, String categoryPath, Long brandId, Compliance compliance) {
        if (c == null) {
            return false;
        }
        boolean noCategory = empty(c.categoryIds());
        boolean noBrand = empty(c.brandIds());
        boolean noCompliance = empty(c.compliance());
        if (noCategory && noBrand && noCompliance) {
            return false;
        }
        boolean category = noCategory
                || (categoryPath != null
                        && c.categoryIds().stream().anyMatch(id -> categoryPath.contains("/" + id + "/")));
        boolean brand = noBrand || (brandId != null && c.brandIds().contains(brandId));
        boolean comp = noCompliance || c.compliance().stream().anyMatch(k -> complianceHas(compliance, k));
        return category && brand && comp;
    }

    static boolean complianceHas(Compliance c, String key) {
        if (c == null) {
            return false;
        }
        return switch (key) {
            case "HAZMAT" -> c.hazmat() != null && c.hazmat().hazmat();
            case "LITHIUM_BATTERY" ->
                c.batteries() != null
                        && c.batteries().type() != null
                        && c.batteries().type().toUpperCase(Locale.ROOT).startsWith("LITHIUM");
            case "PROP65" -> c.prop65() != null && c.prop65().required();
            case "CHILDREN" -> c.children() != null && c.children().childrenProduct();
            default -> false;
        };
    }

    private static boolean empty(List<?> l) {
        return l == null || l.isEmpty();
    }
}
