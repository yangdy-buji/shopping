package com.yuanyuan.product.domain.offer;

import com.yuanyuan.common.BizException;
import com.yuanyuan.product.api.BrandAuthStatus;
import com.yuanyuan.product.api.ContentReviewStatus;
import com.yuanyuan.product.api.OfferStatus;
import com.yuanyuan.product.api.ProductError;
import com.yuanyuan.product.api.ProductStatus;
import java.time.LocalDate;

/** offer 状态迁移与快速通道判定。 */
public final class OfferRules {

    private OfferRules() {}

    /** DRAFT | OFF_SHELF → ON_SHELF；BANNED 商家不能自行上架。 */
    public static void requireCanOnShelf(OfferStatus from) {
        if (from == OfferStatus.BANNED) {
            throw new BizException(ProductError.PRODUCT_OFFER_BANNED);
        }
        if (from == OfferStatus.ON_SHELF) {
            throw new BizException(ProductError.PRODUCT_ILLEGAL_STATE);
        }
    }

    /** ON_SHELF → OFF_SHELF。 */
    public static void requireCanOffShelf(OfferStatus from) {
        if (from != OfferStatus.ON_SHELF) {
            throw new BizException(ProductError.PRODUCT_ILLEGAL_STATE);
        }
    }

    /** 任何状态 → BANNED（已封禁的重复封禁视为非法）。 */
    public static void requireCanBan(OfferStatus from) {
        if (from == OfferStatus.BANNED) {
            throw new BizException(ProductError.PRODUCT_ILLEGAL_STATE);
        }
    }

    /** BANNED → OFF_SHELF。 */
    public static void requireCanUnban(OfferStatus from) {
        if (from != OfferStatus.BANNED) {
            throw new BizException(ProductError.PRODUCT_ILLEGAL_STATE);
        }
    }

    /** 已授权品牌：ACTIVE 且有效期内（valid_to 为空表示长期；按业务日判定）。 */
    public static boolean authorizationEffective(BrandAuthStatus status, LocalDate validTo, LocalDate today) {
        return status == BrandAuthStatus.ACTIVE && (validTo == null || !validTo.isBefore(today));
    }

    /** 读时判定的展示状态：ACTIVE 但已过期显示 EXPIRED。 */
    public static BrandAuthStatus displayStatus(BrandAuthStatus status, LocalDate validTo, LocalDate today) {
        return status == BrandAuthStatus.ACTIVE && validTo != null && validTo.isBefore(today)
                ? BrandAuthStatus.EXPIRED
                : status;
    }

    /**
     * 快速通道：命中产品库（产品 ACTIVE）且品牌在本商家已授权清单中 → APPROVED；其余进入人工审核 PENDING。
     *
     * @param brandAuthorized 产品品牌是否有有效授权（无品牌为 false）
     */
    public static ContentReviewStatus initialReview(ProductStatus productStatus, boolean brandAuthorized) {
        return productStatus == ProductStatus.ACTIVE && brandAuthorized
                ? ContentReviewStatus.APPROVED
                : ContentReviewStatus.PENDING;
    }
}
