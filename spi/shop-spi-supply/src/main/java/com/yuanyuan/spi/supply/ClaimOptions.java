package com.yuanyuan.spi.supply;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 某订单（若干行）当前可发起的索赔。
 *
 * @param types 可选的索赔类型（空集合表示不能索赔）
 * @param reasonCodes 供应商接受的原因码
 * @param deadline 索赔截止时间（未知为 null）
 * @param attributes 供应商专属字段
 */
public record ClaimOptions(
        Set<ClaimType> types, List<String> reasonCodes, Instant deadline, Map<String, String> attributes) {

    public ClaimOptions {
        types = Models.set(types);
        reasonCodes = Models.list(reasonCodes);
        attributes = Models.attrs(attributes);
    }
}
