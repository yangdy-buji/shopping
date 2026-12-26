package com.yuanyuan.config.api;

import com.yuanyuan.spi.ext.Capability;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 扩展定义（专题“模型扩展与打标”§4）。
 *
 * @param targets 适用实体 PRODUCT / OFFER / USER / CART / CART_ITEM / PARENT_ORDER / ORDER / ORDER_ITEM
 * @param writableBy OPS / SELLER / SYSTEM / BUYER
 * @param propagate 传递链，如 OFFER、CART_ITEM、ORDER_ITEM、FULFILLMENT、AFTERSALE
 * @param capabilities 能力影响，如 {"SEARCHABLE": false}
 * @param pendingCapabilities 待复核的能力变更（双人复核），无则为空
 * @param pendingBy 能力变更的提交人
 * @param audienceTag 受众：打了本标签的商品只对带有该会员标的用户开放（{@link ExtAudience}，变更 iteration-5 #1056）；空为不限
 */
public record ExtDefinitionView(
        String code,
        String ownerType,
        long ownerId,
        String kind,
        String valueType,
        List<EnumOption> enumValues,
        Set<String> targets,
        Set<String> writableBy,
        boolean buyerVisible,
        boolean sellerVisible,
        List<String> propagate,
        Map<String, Boolean> capabilities,
        boolean requiredOnPurchase,
        Integer maxLength,
        String status,
        int version,
        Map<String, Boolean> pendingCapabilities,
        Long pendingBy,
        long createdBy,
        Instant updatedAt,
        String audienceTag) {

    public static final String ACTIVE = "ACTIVE";
    public static final String DEPRECATED = "DEPRECATED";

    /** targets 取值：会员（user_tag）。 */
    public static final String USER = "USER";

    /** 不带受众的定义（多数标签）。 */
    public ExtDefinitionView(
            String code,
            String ownerType,
            long ownerId,
            String kind,
            String valueType,
            List<EnumOption> enumValues,
            Set<String> targets,
            Set<String> writableBy,
            boolean buyerVisible,
            boolean sellerVisible,
            List<String> propagate,
            Map<String, Boolean> capabilities,
            boolean requiredOnPurchase,
            Integer maxLength,
            String status,
            int version,
            Map<String, Boolean> pendingCapabilities,
            Long pendingBy,
            long createdBy,
            Instant updatedAt) {
        this(
                code,
                ownerType,
                ownerId,
                kind,
                valueType,
                enumValues,
                targets,
                writableBy,
                buyerVisible,
                sellerVisible,
                propagate,
                capabilities,
                requiredOnPurchase,
                maxLength,
                status,
                version,
                pendingCapabilities,
                pendingBy,
                createdBy,
                updatedAt,
                null);
    }

    public record EnumOption(String value, String label) {}

    /** 可新写入：只有 ACTIVE。 */
    public boolean writable() {
        return ACTIVE.equals(status);
    }

    /** 存量是否生效：ACTIVE 与 DEPRECATED（停止新写入，存量仍生效）；RETIRED 不生效。 */
    public boolean effective() {
        return ACTIVE.equals(status) || DEPRECATED.equals(status);
    }

    public boolean appliesTo(String entityType) {
        return targets != null && targets.contains(entityType);
    }

    public boolean writableBy(String actor) {
        return writableBy != null && writableBy.contains(actor);
    }

    public boolean propagatesTo(String stage) {
        return propagate != null && propagate.contains(stage);
    }

    /** 限定了受众的商品一律不进搜索与商品流：索引与商品流对所有人是同一份，没法按人区分。 */
    public long denyMask() {
        if (!effective()) {
            return 0;
        }
        long mask = Capability.denyMask(capabilities);
        return audienceTag == null ? mask : mask | Capability.SEARCHABLE.mask();
    }

    /** 枚举值的展示名；非枚举或未登记时返回原值。 */
    public String label(String value) {
        if (enumValues != null) {
            for (EnumOption o : enumValues) {
                if (o.value().equals(value)) {
                    return o.label();
                }
            }
        }
        return value;
    }
}
