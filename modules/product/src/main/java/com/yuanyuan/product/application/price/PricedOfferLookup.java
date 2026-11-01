package com.yuanyuan.product.application.price;

import java.util.Collection;
import java.util.Map;

/**
 * 价格子域对 offer 的只读需求（模块内端口）：改价时校验 offer 归属与状态、冗余 productId、按产品聚合起价。
 * 由 offer 子域实现（同模块内部），价格子域不直接读 offer 表。
 */
public interface PricedOfferLookup {

    /** offerId → 摘要；不存在的 id 不在结果中。 */
    Map<Long, PricedOffer> find(Collection<Long> offerIds);

    /** 产品下所有已绑定该产品的 offer（含下架，调用方按 status 过滤）。 */
    Map<Long, PricedOffer> findByProducts(Collection<Long> productIds);

    /**
     * @param productId 待审核产品的 offer 为空：不能设价
     * @param status DRAFT / ON_SHELF / OFF_SHELF / BANNED
     * @param categoryId 所绑定产品的后台类目（类目护栏就近匹配用）；未绑定产品时为空
     */
    record PricedOffer(long offerId, Long productId, long sellerId, String status, boolean giftOnly, Long categoryId) {}
}
