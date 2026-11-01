package com.yuanyuan.trade.api;

import com.yuanyuan.common.Money;
import com.yuanyuan.common.Quantity;
import java.util.List;

/**
 * 计价子域对外接口（专题“价格与金额一致性”§6.2；设计子包 trade.api.pricing 并入 api）。CONFIRM / SUBMIT 经 {@link CheckoutApi}；
 * DISPLAY 给详情页算“预估到手价”（匿名结果按 offerId + 价格版本 + 营销 promotionVersionDigest 缓存 60 秒，收到 PriceChanged、PromotionChanged 失效），
 * CART 给购物车与加购浮层算小计与优惠预估。调用方 web-buyer。迭代 2 营销为空实现，estimatedFinalPrice = effectivePrice。
 */
public interface PriceCalcApi {

    /** 详情页预估到手价；userId、zip 可空。 */
    List<DisplayPriceView> display(DisplayPriceQuery query);

    /** 购物车小计与优惠预估（游客 userId 为空）。 */
    CartPriceView cart(Long userId, List<CartLineInput> lines);

    /**
     * @param lineKey 游客购物车由前端传入
     * @param quantity 设计为 int；数量统一用 Quantity（总纲 §11，变更 #26）
     */
    record CartLineInput(
            String lineKey,
            long offerId,
            Long planId,
            List<Long> serviceOfferIds,
            Quantity quantity,
            boolean selected) {}

    record DisplayPriceQuery(List<Long> offerIds, Long userId, String zip) {}

    /** @param estimated true 表示结果含“领券后约”的预估 */
    record DisplayPriceView(
            long offerId,
            Money regularPrice,
            Money effectivePrice,
            Money estimatedFinalPrice,
            List<String> promotionTags,
            CouponHint bestCoupon,
            long priceVersion,
            boolean estimated) {}

    /** 预估到手价用到的券；claimed = true → “到手价 $X”，false → “领券后约 $X”并展示领券入口。 */
    record CouponHint(Long couponId, Long templateId, boolean claimed, Money discount) {}

    record CartPriceView(
            Money itemAmount,
            Money orderPromo,
            Money estimatedCoupon,
            Money estimatedSubtotal,
            List<SellerPromoHint> hints) {}

    record SellerPromoHint(long sellerId, String text, Money gapToNextTier) {}
}
