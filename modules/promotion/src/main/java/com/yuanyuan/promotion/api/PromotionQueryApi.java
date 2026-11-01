package com.yuanyuan.promotion.api;

import java.util.List;
import java.util.Map;

/** 内部查询（营销“服务接口（Java）”PromotionQueryApi；调用方：搜索全量重建索引）。迭代 3 新增，实现随切片 2。 */
public interface PromotionQueryApi {

    /** 批量取商品当前生效的活动标签，key = offerId；每批不超过 500。 */
    Map<Long, List<BuyerCouponApi.PromotionTagView>> tagsByOffers(List<Long> offerIds);
}
