package com.yuanyuan.config.api;

import com.yuanyuan.common.ext.Capability;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 扩展定义（专题“模型扩展与打标”§4）。
 *
 * @param targets 适用实体 PRODUCT / OFFER / CART / CART_ITEM / PARENT_ORDER / ORDER / ORDER_ITEM
 * @param writableBy OPS / SELLER / SYSTEM / BUYER
 * @param propagate 传递链，如 OFFER、CART_ITEM、ORDER_ITEM、FULFILLMENT、AFTERSALE
 * @param capabilities 能力影响，如 {"SEARCHABLE": false}
 * @param pendingCapabilities 待复核的能力变更（双人复核），无则为空
 * @param pendingBy 能力变更的提交人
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
        Instant updatedAt) {

    public static final String ACTIVE = "ACTIVE";
    public static final String DEPRECATED = "DEPRECATED";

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

    public long denyMask() {
        return effective() ? Capability.denyMask(capabilities) : 0;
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
