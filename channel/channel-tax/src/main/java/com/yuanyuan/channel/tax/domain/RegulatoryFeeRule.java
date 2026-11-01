package com.yuanyuan.channel.tax.domain;

import com.yuanyuan.common.Money;
import java.time.LocalDate;
import java.util.Locale;

/**
 * 州规定向买家收取的费用规则（REGULATORY_FEE，如科罗拉多、明尼苏达零售配送费；设计“价格与金额一致性”§4.3）。设计只点名了费用，
 * 未给金额与口径，这里做成可热调的规则（运行参数 tax.regulatory-fee.rules），种子金额待税务确认（迭代 2 设计变更 #54）。
 *
 * @param code 费用代码，记入 REGULATORY_FEE 明细 source_id，如 CO_RETAIL_DELIVERY_FEE
 * @param state 收货州
 * @param amount 每次收取的金额
 * @param scope ORDER：一次结算（父单）收一次，落在第一个符合条件的子单；SHIPMENT：每个符合条件的子单各收一次
 * @param minTaxableAmount 门槛：应税商品金额（优惠后）不低于此值才收；ORDER 按父单合计、SHIPMENT 按子单
 * @param effectiveFrom 生效日（含，业务日 America/Los_Angeles），可空
 * @param effectiveTo 失效日（不含），可空
 */
public record RegulatoryFeeRule(
        String code,
        String state,
        Money amount,
        Scope scope,
        Money minTaxableAmount,
        LocalDate effectiveFrom,
        LocalDate effectiveTo) {

    public enum Scope {
        ORDER,
        SHIPMENT
    }

    public boolean appliesTo(String shipToState, LocalDate businessDate) {
        return shipToState != null
                && state.equalsIgnoreCase(shipToState.toUpperCase(Locale.ROOT))
                && (effectiveFrom == null || !businessDate.isBefore(effectiveFrom))
                && (effectiveTo == null || businessDate.isBefore(effectiveTo));
    }
}
