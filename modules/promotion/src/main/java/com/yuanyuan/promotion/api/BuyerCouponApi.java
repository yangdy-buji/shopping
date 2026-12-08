package com.yuanyuan.promotion.api;

import com.yuanyuan.common.Money;
import com.yuanyuan.common.PageQuery;
import com.yuanyuan.common.PageResult;
import com.yuanyuan.common.Quantity;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Map;

/**
 * 买家券（营销“服务接口（Java）”BuyerCouponApi；调用方 web-buyer，buyerId 由接口层从登录态填入；DISPLAY 场景可空）。迭代 3 新增，实现随切片 2。
 */
public interface BuyerCouponApi {

    /** 可领的券（offerId 为空为领券中心，否则为详情页该商品可用的券）；claimed 表示已领。 */
    List<ClaimableCouponView> listClaimable(Long buyerId, Long offerId);

    /** 领券：幂等键 requestId；内部调风控 identityKeys 取合并身份键，超每人限领抛 PROMO_CLAIM_LIMIT，领完抛 PROMO_TEMPLATE_EXHAUSTED。 */
    CouponView claim(ClaimCommand command);

    /** “我的券”页主动兑换优惠码：立即扣减并生成可用券；幂等键 requestId；输错计入限流，超限抛 PROMO_CODE_CHALLENGE_REQUIRED。 */
    CouponView redeemCode(RedeemCodeCommand command);

    PageResult<CouponView> myCoupons(Long buyerId, CouponTab tab, PageQuery page);

    /** 详情页、列表页活动标签，key = offerId；与 PromotionQueryApi.tagsByOffers 同一实现，每批不超过 500。 */
    Map<Long, List<PromotionTagView>> promotionTags(List<Long> offerIds);

    record ClaimCommand(String requestId, Long buyerId, Long templateId, PromotionCalcApi.ClientContext client) {}

    record RedeemCodeCommand(
            String requestId,
            Long buyerId,
            String code,
            PromotionCalcApi.ClientContext client,
            String challengeToken) {}

    record ClaimableCouponView(
            Long templateId,
            String name,
            CouponType type,
            Money faceValue,
            BigDecimal percentOff,
            Money maxDiscount,
            Money threshold,
            String validityText,
            String termsVersion,
            boolean claimed) {}

    /**
     * @param purpose MARKETING / COMPENSATION（赔付券）
     * @param expiringSoon 3 天内到期
     */
    record CouponView(
            Long couponId,
            Long templateId,
            String name,
            CouponType type,
            CouponPurpose purpose,
            CouponSource source,
            Money faceValue,
            BigDecimal percentOff,
            Money maxDiscount,
            Money threshold,
            String scopeText,
            Instant validFrom,
            Instant validTo,
            CouponStatus status,
            String usedOrderNo,
            String termsVersion,
            boolean expiringSoon) {}

    /**
     * 券详情（小程序券详情页，cn-#56）：只给本人的券；不是本人的或不存在为空。适用范围摘要与活动详情同一口径。
     */
    default java.util.Optional<CouponDetailView> couponDetail(long buyerId, long couponId) {
        return java.util.Optional.empty();
    }

    /** @param scope 券模板的适用范围摘要（offer 级范围换算成所属产品） */
    record CouponDetailView(CouponView coupon, ScopeSummary scope) {}

    record GiftPreview(Long offerId, String title, String imageUrl, Money unitValue, Quantity qty, boolean available) {}

    /**
     * 活动详情（中国站 §5.11 第 4 条 G10，C4-1b，cn-#41；两站共用）：只给当前生效（ACTIVE 且在起止时间内）的活动，未开始、暂停、已结束、不存在为空。
     * 文案用活动标签（{@link PromotionTagView#text} 同一口径），不给运营填写的活动名；offer 级范围换算成所属产品。
     */
    default java.util.Optional<PromotionDetailView> promotionDetail(long promotionId) {
        return java.util.Optional.empty();
    }

    /**
     * @param label 买家可见的活动说明（与活动标签相同）
     * @param endAt 为空表示长期有效
     * @param tiers 满减阶梯（按门槛升序）；非满减为空
     * @param freeShipping 满额包邮规则；非包邮为空
     * @param gift 买赠规则；非买赠为空
     * @param includeSalePrice 特价商品是否参与
     */
    record PromotionDetailView(
            long promotionId,
            PromotionType type,
            String label,
            java.time.Instant startAt,
            java.time.Instant endAt,
            List<Tier> tiers,
            FreeShippingRule freeShipping,
            GiftDetail gift,
            boolean includeSalePrice,
            ScopeSummary scope,
            String termsVersion) {}

    /**
     * 适用范围摘要：allItems = 不限商品（排除仍生效）；productIds 含 offer 级范围换算出的产品。
     *
     * @param fulfillmentTypes 适用的履约类型，空表示不限
     */
    record ScopeSummary(
            boolean allItems,
            java.util.Set<Long> categoryIds,
            java.util.Set<Long> brandIds,
            java.util.Set<Long> productIds,
            java.util.Set<Long> excludeProductIds,
            java.util.Set<String> fulfillmentTypes,
            boolean includeServices) {}

    /** 买赠：门槛（AMOUNT 为金额、QUANTITY 为件数）、是否每满一次送一份、每单上限、赠品池 M 选 N、每人上限。 */
    record GiftDetail(
            GiftTrigger trigger,
            java.math.BigDecimal threshold,
            boolean repeatable,
            int perOrderMax,
            int chooseCount,
            Integer perBuyerLimit,
            List<GiftOption> pool,
            String returnPolicyText) {}

    /** @param text 如“满 $50 减 $5”“满 $35 包邮”“买就送”；非 GIFT 时 gifts 为空 */
    record PromotionTagView(
            Long promotionId, PromotionType type, String text, List<GiftPreview> gifts, String termsVersion) {}
}
