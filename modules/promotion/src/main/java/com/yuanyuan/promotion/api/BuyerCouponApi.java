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

    record GiftPreview(Long offerId, String title, String imageUrl, Money unitValue, Quantity qty, boolean available) {}

    /** @param text 如“满 $50 减 $5”“满 $35 包邮”“买就送”；非 GIFT 时 gifts 为空 */
    record PromotionTagView(
            Long promotionId, PromotionType type, String text, List<GiftPreview> gifts, String termsVersion) {}
}
