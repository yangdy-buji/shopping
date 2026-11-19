package com.yuanyuan.analytics.api;

import com.yuanyuan.common.Money;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;

/**
 * 按商品的流量与归因（平台 SPI 计划 X1，待定 X1-3；评审页 A5 站内来源的回流信号）。只读，给选品的站内热度来源用。区间为支付时间 / 点击小时的
 * UTC [from, to)，最长 92 天。
 */
public interface ProductTrafficApi {

    /** 单次最多返回的行数。 */
    int MAX_LIMIT = 500;

    /**
     * 按商品的归因订单（{@code ana_order_offer} × 最后一次非直接访问模型）：子单数、其中来自非直接来源的权重和与收入；按子单数倒序。
     * 开关 {@code analytics.attribution} 关闭期间的订单不在内。
     */
    List<ProductOrders> ordersByProduct(Instant from, Instant to, int limit);

    /** 目标是商品详情页（{@code /p/<slug>-<款 id>}）的短链点击（不含机器人），按款汇总，点击数倒序。 */
    List<FamilyClicks> shortLinkClicksByFamily(Instant from, Instant to, int limit);

    /**
     * @param productId 商品 id
     * @param title 最近一次下单时的标题快照
     * @param orders 含该商品的子单数
     * @param attributedOrders 其中归因到非直接来源的权重和（最后一次非直接访问模型）
     * @param attributedRevenue 非直接来源的归因收入（子单级，不按商品行拆分）
     */
    record ProductOrders(
            long productId, String title, long orders, BigDecimal attributedOrders, Money attributedRevenue) {}

    /**
     * @param familyId 款 id
     * @param slug 目标路径里的 slug（可读的商品名）
     * @param clicks 点击数（不含机器人）
     */
    record FamilyClicks(long familyId, String slug, long clicks) {}
}
