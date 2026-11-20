package com.yuanyuan.trade.api;

import com.yuanyuan.common.Money;
import java.time.Instant;
import java.util.Collection;
import java.util.Map;

/**
 * 按商品（offer）的销量与销售额（平台 SPI 计划 X4，待定 X4-1：只读追加）。调用方：selection（上架后复盘、命中率）。区间为子单支付时间的 UTC
 * [from, to)，最长 92 天；只统计已支付的子单（含之后关闭、退款的——退款另由售后统计给出），赠品行不计。
 */
public interface ProductSalesQueryApi {

    /** 单次最多查询的 offer 数。 */
    int MAX_OFFERS = 200;

    /** 区间最长天数。 */
    int MAX_DAYS = 92;

    /**
     * 按 offer 汇总；区间内没有销售的 offer 不在结果里。offerIds 为空返回空；超过 {@link #MAX_OFFERS} 个或区间不合法抛
     * {@code COMMON_INVALID_ARGUMENT}。
     */
    Map<Long, OfferSales> salesByOffer(Collection<Long> offerIds, Instant from, Instant to);

    /**
     * @param orders 含该 offer 的已支付子单数
     * @param units 件数（订单行数量之和）
     * @param revenue 销售额（订单行原价金额之和，不含税与运费）
     * @param discount 优惠分摊（订单行优惠之和，正数）
     * @param refunded 订单行已退金额（截至查询时）
     * @param chargebacks 其中发生过拒付（支付争议）的子单数
     */
    record OfferSales(long orders, long units, Money revenue, Money discount, Money refunded, long chargebacks) {}
}
