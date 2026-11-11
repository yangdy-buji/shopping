package com.yuanyuan.promotion.api;

import com.yuanyuan.common.Money;
import java.util.Optional;
import java.util.Set;

/**
 * 全店级活动的只读查询（买家站公告条、首页保障条、详情页购买区的“满额包邮”；VS Mall 改版，设计变更 iteration-5 #625）。
 * 生效判定与计价同源（ACTIVE 且在起止时间内，读时判定）；调用方 web-buyer 公开接口，结果缓存 60 秒。
 */
public interface StorePromotionApi {

    /**
     * 卖家当前生效的“全店满额包邮”：FREE_SHIPPING 活动，范围不限（不按类目 / 品牌 / 商品 / 标签圈品、没有排除项，
     * 履约类型不限或包含实物），预算未用完；多个时取门槛最低者。没有时为 empty（买家站不展示包邮文案）。
     */
    Optional<StoreFreeShippingView> storeFreeShipping(long sellerId);

    /**
     * @param threshold 门槛（按卖家参与金额累计）；0 表示不设门槛
     * @param shippingMethods 适用的配送方式（如 STANDARD）；空表示不限
     * @param includeSalePrice 限时价商品是否计入门槛
     */
    record StoreFreeShippingView(
            long promotionId, Money threshold, Set<String> shippingMethods, boolean includeSalePrice) {}
}
