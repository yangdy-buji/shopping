package com.yuanyuan.payment.domain;

import com.yuanyuan.common.Money;
import com.yuanyuan.payment.api.PaymentMethodType;
import java.math.BigDecimal;
import java.util.Set;

/**
 * 渠道路由规则（设计 08-支付“注册与路由”；迭代 5 切片 5E，变更 iteration-5 #101）：provider_route 一行的条件。纯计算，不访问库。
 *
 * @param methods 适用的支付方式；空表示任意
 * @param currencies 适用币种（ISO 4217）；空表示任意
 * @param minAmount 金额下限（含），可空
 * @param maxAmount 金额上限（含），可空
 * @param rolloutPercent 灰度比例 0–100（按付款方 id 稳定分桶）
 */
public record RouteRule(
        long id,
        String provider,
        int priority,
        Set<PaymentMethodType> methods,
        Set<String> currencies,
        BigDecimal minAmount,
        BigDecimal maxAmount,
        int rolloutPercent) {

    /** 是否命中：支付方式、币种、金额区间与灰度桶都满足。金额为空（只问支付方式）时不比金额与币种。 */
    public boolean matches(PaymentMethodType method, Money amount, long bucketKey) {
        if (!methods.isEmpty() && !methods.contains(method)) {
            return false;
        }
        if (amount != null) {
            if (!currencies.isEmpty() && !currencies.contains(amount.currency().getCurrencyCode())) {
                return false;
            }
            if (minAmount != null && amount.amount().compareTo(minAmount) < 0) {
                return false;
            }
            if (maxAmount != null && amount.amount().compareTo(maxAmount) > 0) {
                return false;
            }
        }
        return bucket(bucketKey) < rolloutPercent;
    }

    /** 稳定分桶 0–99：同一付款方每次结果相同；规则 id 参与混合（不同规则的灰度互不相关）。 */
    public int bucket(long key) {
        long h = (key * 0x9E3779B97F4A7C15L) ^ (id * 0xC2B2AE3D27D4EB4FL);
        h ^= h >>> 31;
        return (int) Math.floorMod(h, 100L);
    }
}
