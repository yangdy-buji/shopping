package com.yuanyuan.promotion.api;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/** 内部查询（营销“服务接口（Java）”PromotionQueryApi；调用方：搜索）。迭代 3 新增，实现随切片 2。 */
public interface PromotionQueryApi {

    /** 批量取商品当前生效的活动标签，key = offerId；每批不超过 500。 */
    Map<Long, List<BuyerCouponApi.PromotionTagView>> tagsByOffers(List<Long> offerIds);

    /**
     * 活动商品筛选（买家搜索 {@code promotion} 参数、购物车凑单提示“Shop qualifying items”，变更 iteration-5 #760）：
     * 当前生效（与计价同一判定：ACTIVE 且在起止时间内）的满减或包邮活动的适用范围；未开始、暂停、已结束、不存在时为空，
     * 未生效活动的范围不会经此泄露。
     */
    Optional<QualifyingScopeView> qualifyingScope(long promotionId);

    /**
     * 券适用商品筛选（买家搜索 {@code coupon} 参数、券详情页“适用商品”，cn-#56）：券模板的适用范围。草稿（未启用）或不存在的模板为空；
     * 已暂停、已结束的模板仍给范围（已发出的券在有效期内照常可用）。返回值里 promotionId 为券模板 id、type 为 null、
     * label 为券名（买家在“我的券”里看到的同一名称）、includeSalePrice 恒为 true。
     */
    default Optional<QualifyingScopeView> couponQualifyingScope(long templateId) {
        return Optional.empty();
    }

    /**
     * 搜索按产品建索引，offer 级范围换算成所属产品（一期自营一个产品一个 offer，换算等价）。
     *
     * @param sellerId 所属卖家；{@link #ALL_SELLERS} = 全站商家（平台券，变更 iteration-5 #1067）
     * @param label 买家可见的活动说明（与活动标签同一文案，如 “Save $10 on $150+”），不是运营填写的活动名
     * @param includeSalePrice 特价商品是否参与；搜索索引不区分特价，仅供展示说明，是否计入门槛以购物车计价为准
     * @param scope 原始适用范围（排除优先，包含取并集，各集合为空表示不限）
     * @param offerProductIds scope.offerIds 所属产品
     * @param excludedOfferProductIds scope.excludeOfferIds 所属产品
     */
    record QualifyingScopeView(
            long promotionId,
            long sellerId,
            PromotionType type,
            String label,
            boolean includeSalePrice,
            ScopeRule scope,
            Set<Long> offerProductIds,
            Set<Long> excludedOfferProductIds) {

        public static final long ALL_SELLERS = 0;

        public QualifyingScopeView {
            offerProductIds = offerProductIds == null ? Set.of() : Set.copyOf(offerProductIds);
            excludedOfferProductIds = excludedOfferProductIds == null ? Set.of() : Set.copyOf(excludedOfferProductIds);
        }
    }
}
