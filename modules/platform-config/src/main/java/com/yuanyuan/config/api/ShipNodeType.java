package com.yuanyuan.config.api;

import java.util.Arrays;
import java.util.Locale;
import java.util.Optional;

/**
 * 发货节点类型（业务身份解析的入参，平台 SPI 计划 A2，变更 platform-spi #5）。前三项与库存 warehouse.type 的取值一致；
 * {@link #SUPPLIER} 是供应商虚拟仓，库存模块在供应链 S1 才加，这里先预留，解析为业务形态段 {@code dropship}。
 */
public enum ShipNodeType {
    SELF_OPERATED,
    THIRD_PARTY,
    SELLER_SITE,
    /** 供应商虚拟仓（供应商直发）。 */
    SUPPLIER;

    /** 按 warehouse.type 解析：忽略大小写与首尾空白；空或未知返回 empty（按普通实物处理）。 */
    public static Optional<ShipNodeType> parse(String value) {
        if (value == null || value.isBlank()) {
            return Optional.empty();
        }
        String v = value.trim().toUpperCase(Locale.ROOT);
        return Arrays.stream(values()).filter(t -> t.name().equals(v)).findFirst();
    }
}
