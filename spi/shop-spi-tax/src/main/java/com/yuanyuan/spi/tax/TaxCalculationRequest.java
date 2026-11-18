package com.yuanyuan.spi.tax;

import com.yuanyuan.common.Money;
import com.yuanyuan.spi.Address;
import java.util.List;
import java.util.Objects;

/**
 * 一个分组（一个发货地）的计税请求。
 *
 * @param groupKey 分组键（子单号或计价阶段的分组键，只用于日志与对账）
 * @param currency 币种（ISO 4217，如 {@code USD}）
 * @param shipTo 收货地址（个人信息，不得写日志）
 * @param shipFrom 发货地址，可为 {@code null}
 * @param lines 计税行，行键不重复
 * @param shipping 运费（已扣除运费优惠），没有运费时为 {@code null} 或 0
 */
public record TaxCalculationRequest(
        String groupKey,
        String currency,
        Address shipTo,
        Address shipFrom,
        List<TaxCalculationLine> lines,
        Money shipping) {

    public TaxCalculationRequest {
        Objects.requireNonNull(currency, "currency");
        Objects.requireNonNull(shipTo, "shipTo");
        lines = lines == null ? List.of() : List.copyOf(lines);
    }
}
