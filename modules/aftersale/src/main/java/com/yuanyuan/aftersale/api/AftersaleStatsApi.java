package com.yuanyuan.aftersale.api;

import com.yuanyuan.common.Money;
import java.time.Instant;
import java.util.Collection;
import java.util.Map;

/**
 * 按商品（offer）的售后统计（平台 SPI 计划 X4，待定 X4-1：只读追加）。调用方：selection（上架后复盘的退货率、未收到货、纠纷）。区间为售后单
 * 申请时间的 UTC [from, to)，最长 92 天；被驳回、撤销或超时关闭（未退款）的售后单不计，赠品行不计。
 */
public interface AftersaleStatsApi {

    int MAX_OFFERS = 200;

    int MAX_DAYS = 92;

    /** 按 offer 汇总；区间内没有售后的 offer 不在结果里。超过上限或区间不合法抛 {@code COMMON_INVALID_ARGUMENT}。 */
    Map<Long, OfferAftersale> byOffer(Collection<Long> offerIds, Instant from, Instant to);

    /**
     * @param aftersales 含该 offer 的有效售后单数
     * @param returns 其中退货退款（RETURN_REFUND）
     * @param notReceived 其中原因为未收到货（NOT_RECEIVED）
     * @param disputes 其中升级到平台介入或转客服工单的
     * @param refunded 该 offer 售后行同意退款金额之和（退款成功的单）
     */
    record OfferAftersale(long aftersales, long returns, long notReceived, long disputes, Money refunded) {}
}
