package com.yuanyuan.common.ext;

import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * 一次业务处理涉及的实体标签视图（专题 §9.1）：实体级 + 行级；能力已按拒绝优先判定。业务代码经它读标签、属性与能力，不自行解析 JSON。
 * 值一律是字符串（order_item.tags、ext_attrs 的快照形态）。
 *
 * @param entityTags 订单 / 父单 / 商品级标签与参数
 * @param lineTags lineKey → 标签
 * @param lineAttrs lineKey → 扩展属性
 * @param lineDenied lineKey → 被拒绝的能力
 * @param sellerId 没有卖家语境时为 0
 * @param fulfillmentType 履约类型名称，没有为空
 */
public record TagContext(
        Map<String, String> entityTags,
        Map<String, Map<String, String>> lineTags,
        Map<String, Map<String, String>> lineAttrs,
        Map<String, Set<Capability>> lineDenied,
        long sellerId,
        String fulfillmentType) {

    /** 只有一行时的行键（{@link #forLine}）。 */
    public static final String LINE = "line";

    private static final TagContext EMPTY = new TagContext(Map.of(), Map.of(), Map.of(), Map.of(), 0L, null);

    public static TagContext empty() {
        return EMPTY;
    }

    /** 实体级上下文（履约单、整单判定）。 */
    public static TagContext ofEntity(Map<String, String> tags, long sellerId, String fulfillmentType) {
        return new TagContext(nullToEmpty(tags), Map.of(), Map.of(), Map.of(), sellerId, fulfillmentType);
    }

    /**
     * 单行上下文（加购、上架、详情页、作业指引等逐实体判定）。
     *
     * @param capFlags offer.cap_flags；能力位拒绝优先，已在物化时算好
     */
    public static TagContext forLine(
            Map<String, String> tags, Map<String, String> attrs, long capFlags, long sellerId, String fulfillmentType) {
        return new TagContext(
                Map.of(),
                Map.of(LINE, nullToEmpty(tags)),
                Map.of(LINE, nullToEmpty(attrs)),
                Map.of(LINE, Capability.deniedBy(capFlags)),
                sellerId,
                fulfillmentType);
    }

    public boolean hasTag(String code) {
        return entityTags.containsKey(code);
    }

    public boolean lineHasTag(String lineKey, String code) {
        return lineTags.getOrDefault(lineKey, Map.of()).containsKey(code);
    }

    public Optional<String> attr(String lineKey, String code) {
        return Optional.ofNullable(lineAttrs.getOrDefault(lineKey, Map.of()).get(code));
    }

    public boolean allows(String lineKey, Capability c) {
        return !lineDenied.getOrDefault(lineKey, Set.of()).contains(c);
    }

    /** 匹配用：实体级或任一行带这个标签。 */
    boolean anyHasTag(String code) {
        return hasTag(code) || lineTags.values().stream().anyMatch(m -> m.containsKey(code));
    }

    /** 匹配用：实体级或任一行的属性等于 value；value 为空表示有这个属性即可。 */
    boolean anyHasAttr(String code, String value) {
        if (value == null ? entityTags.containsKey(code) : value.equals(entityTags.get(code))) {
            return true;
        }
        return lineAttrs.values().stream()
                .anyMatch(m -> value == null ? m.containsKey(code) : value.equals(m.get(code)));
    }

    /** 匹配用：任一行被拒绝这个能力。 */
    boolean anyDenied(Capability c) {
        return lineDenied.values().stream().anyMatch(s -> s.contains(c));
    }

    private static Map<String, String> nullToEmpty(Map<String, String> m) {
        return m == null ? Map.of() : m;
    }
}
