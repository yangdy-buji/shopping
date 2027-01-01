package com.yuanyuan.spi.instant;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Objects;

/**
 * 要送的一件货：询价与下单共用。
 *
 * @param from 取货点
 * @param to 收货人
 * @param items 货品明细，至少一项
 * @param weightKg 总重（千克，大于 0）
 * @param volumeCm3 总体积（立方厘米），未知为空
 * @param pickupAt 预约取货时间；为空表示立即取货
 * @param storeRef 取货点在服务商处的门店编号；按个人业务下单时为空
 */
public record InstantDraft(
        InstantParty from,
        InstantParty to,
        List<InstantItem> items,
        BigDecimal weightKg,
        BigDecimal volumeCm3,
        Instant pickupAt,
        String storeRef) {

    public InstantDraft {
        Objects.requireNonNull(from, "from");
        Objects.requireNonNull(to, "to");
        items = List.copyOf(items);
        if (items.isEmpty()) {
            throw new IllegalArgumentException("at least one item");
        }
        if (weightKg == null || weightKg.signum() <= 0) {
            throw new IllegalArgumentException("weight must be positive");
        }
        if (volumeCm3 != null && volumeCm3.signum() <= 0) {
            throw new IllegalArgumentException("volume must be positive");
        }
    }
}
