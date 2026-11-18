package com.yuanyuan.spi.ext;

import com.yuanyuan.spi.BizContext;
import com.yuanyuan.spi.BizIdentity;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * 把一次业务处理涉及的标签、扩展属性、能力位、商家与履约类型组装成业务扩展用的 {@link BizContext}（平台 SPI 计划 R3：原 {@code TagContext}
 * 并入 {@code BizContext} 的场景与属性）。匹配口径与原 {@code TagContext} 相同（{@link ExtensionMatch}）：
 *
 * <ul>
 *   <li>实体级标签（订单 / 父单 / 商品级标签与参数）：场景 {@code tag:<code>}，同时作为属性 {@code <code> = <值>}；
 *   <li>行级标签：场景 {@code tag:<code>}；行级扩展属性：属性 {@code <code> = <值>}；
 *   <li>能力位（offer.cap_flags，拒绝优先，物化时已算好）：场景 {@code denied:<能力>}；
 *   <li>商家（大于 0 时）：场景 {@code seller:<id>}；履约类型：场景 {@code fulfillment:<类型>}。
 * </ul>
 * 值一律是字符串（order_item.tags、ext_attrs 的快照形态）。业务代码经它组装，不自行拼场景字符串。
 */
public final class ExtFacts {

    public static final String TAG = "tag:";
    public static final String DENIED = "denied:";
    public static final String SELLER = "seller:";
    public static final String FULFILLMENT = "fulfillment:";

    private final BizIdentity identity;
    private final Set<String> scenes = new LinkedHashSet<>();
    private final Map<String, Set<String>> attributes = new LinkedHashMap<>();
    private String documentNo;

    private ExtFacts(BizIdentity identity) {
        this.identity = Objects.requireNonNull(identity, "identity");
    }

    public static ExtFacts of(BizIdentity identity) {
        return new ExtFacts(identity);
    }

    /** 单行上下文（加购、上架、详情页、作业指引等逐实体判定）。 */
    public static BizContext forLine(
            BizIdentity identity,
            Map<String, String> tags,
            Map<String, String> attrs,
            long capFlags,
            long sellerId,
            String fulfillmentType) {
        return of(identity)
                .lineTags(tags)
                .lineAttrs(attrs)
                .capFlags(capFlags)
                .seller(sellerId)
                .fulfillment(fulfillmentType)
                .build();
    }

    /** 实体级上下文（履约单、整单判定）。 */
    public static BizContext ofEntity(
            BizIdentity identity, Map<String, String> tags, long sellerId, String fulfillmentType) {
        return of(identity)
                .entityTags(tags)
                .seller(sellerId)
                .fulfillment(fulfillmentType)
                .build();
    }

    /** 实体级标签与参数：既是标签也是属性。 */
    public ExtFacts entityTags(Map<String, String> tags) {
        if (tags != null) {
            tags.forEach((code, value) -> {
                scenes.add(TAG + code);
                attribute(code, value);
            });
        }
        return this;
    }

    /** 一行的标签。 */
    public ExtFacts lineTags(Map<String, String> tags) {
        if (tags != null) {
            tags.keySet().forEach(code -> scenes.add(TAG + code));
        }
        return this;
    }

    /** 一行的扩展属性。 */
    public ExtFacts lineAttrs(Map<String, String> attrs) {
        if (attrs != null) {
            attrs.forEach(this::attribute);
        }
        return this;
    }

    /** offer.cap_flags：被拒绝的能力。 */
    public ExtFacts capFlags(long capFlags) {
        for (Capability c : Capability.deniedBy(capFlags)) {
            denied(c);
        }
        return this;
    }

    public ExtFacts denied(Capability capability) {
        scenes.add(DENIED + capability.name());
        return this;
    }

    /** 没有卖家语境（0）时不加场景。 */
    public ExtFacts seller(long sellerId) {
        if (sellerId != 0) {
            scenes.add(SELLER + sellerId);
        }
        return this;
    }

    /** 履约类型名称；为空不加场景。 */
    public ExtFacts fulfillment(String fulfillmentType) {
        if (fulfillmentType != null && !fulfillmentType.isBlank()) {
            scenes.add(FULFILLMENT + fulfillmentType);
        }
        return this;
    }

    public ExtFacts documentNo(String no) {
        this.documentNo = no;
        return this;
    }

    public BizContext build() {
        return new BizContext(identity, scenes, documentNo, null, attributes);
    }

    private void attribute(String code, String value) {
        Set<String> values = attributes.computeIfAbsent(code, k -> new LinkedHashSet<>());
        if (value != null) {
            values.add(value);
        }
    }
}
