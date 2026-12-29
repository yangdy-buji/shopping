package com.yuanyuan.promotion.domain;

import com.yuanyuan.common.Money;
import com.yuanyuan.promotion.api.Bearer;
import com.yuanyuan.promotion.api.CouponPurpose;
import com.yuanyuan.promotion.api.CouponStatus;
import com.yuanyuan.promotion.api.CouponType;
import com.yuanyuan.promotion.api.ScopeRule;
import java.math.BigDecimal;
import java.time.Instant;

/**
 * 计算用的券候选：买家已领的券（couponId 非空）、DISPLAY 模式下可领未领的模板（couponId 与 codeId 为空），或结算页输入的有效优惠码
 * （codeId 非空，提交时 lock 才兑换成绑定券）。
 *
 * @param faceValue 券面额（赔付券取券上的覆盖面额）；SHIPPING_OFF 为抵扣上限，null 表示运费全免
 * @param lockedOrderNo 锁定它的父单号（status = LOCKED）
 * @param budgetRemaining 模板（或通用码）剩余预算，null 表示不限（赔付券不占营销预算）
 * @param claimed 已领（DISPLAY 文案“到手价”与“领券后约”）
 */
public record CouponCandidate(
        Long couponId,
        long templateId,
        Long codeId,
        long sellerId,
        String name,
        CouponType type,
        Money faceValue,
        BigDecimal percentOff,
        Money maxDiscount,
        Money threshold,
        ScopeRule scope,
        boolean stackWithThreshold,
        Bearer bearer,
        CouponPurpose purpose,
        Instant validFrom,
        Instant validTo,
        CouponStatus status,
        String lockedOrderNo,
        int templateVersion,
        Money budgetRemaining,
        boolean claimed,
        boolean crossSeller) {

    /** 旧签名：只用在券所属卖家的商品上（跨商家为变更 iteration-5 #1067 追加）。 */
    public CouponCandidate(
            Long couponId,
            long templateId,
            Long codeId,
            long sellerId,
            String name,
            CouponType type,
            Money faceValue,
            BigDecimal percentOff,
            Money maxDiscount,
            Money threshold,
            ScopeRule scope,
            boolean stackWithThreshold,
            Bearer bearer,
            CouponPurpose purpose,
            Instant validFrom,
            Instant validTo,
            CouponStatus status,
            String lockedOrderNo,
            int templateVersion,
            Money budgetRemaining,
            boolean claimed) {
        this(
                couponId,
                templateId,
                codeId,
                sellerId,
                name,
                type,
                faceValue,
                percentOff,
                maxDiscount,
                threshold,
                scope,
                stackWithThreshold,
                bearer,
                purpose,
                validFrom,
                validTo,
                status,
                lockedOrderNo,
                templateVersion,
                budgetRemaining,
                claimed,
                false);
    }

    public static final String REF_COUPON = "COUPON";
    public static final String REF_PROMO_CODE = "PROMO_CODE";
    public static final String REF_TEMPLATE = "COUPON_TEMPLATE";

    /** 分摊与明细的来源类型：已领券 COUPON；优惠码兑换前 PROMO_CODE（sourceId = 码 id）；未领模板 COUPON_TEMPLATE（只在 DISPLAY）。 */
    public String refType() {
        if (couponId != null) {
            return REF_COUPON;
        }
        return codeId != null ? REF_PROMO_CODE : REF_TEMPLATE;
    }

    public long refId() {
        if (couponId != null) {
            return couponId;
        }
        return codeId != null ? codeId : templateId;
    }

    public boolean shipping() {
        return type == CouponType.SHIPPING_OFF;
    }
}
