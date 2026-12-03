package com.yuanyuan.web.buyer.promotion;

import com.yuanyuan.common.BizException;
import com.yuanyuan.common.web.auth.PublicEndpoint;
import com.yuanyuan.promotion.api.BuyerCouponApi;
import com.yuanyuan.promotion.api.PromotionError;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 活动详情（中国站 §5.11 第 4 条 G10，C4-1b，cn-#41；两站共用，公开）：规则、满减阶梯、包邮门槛、买赠、适用范围；
 * 只给当前生效的活动，其余 404 PROMO_PROMOTION_NOT_FOUND。适用商品列表用搜索 {@code promotion} 参数（与购物车“凑单”同一入口）。
 */
@Tag(name = "buyer-coupon")
@RestController
@RequestMapping("/api/buyer/v1/promotions")
@PublicEndpoint
class PromotionDetailController {

    private static final CacheControl PUBLIC_60S =
            CacheControl.maxAge(Duration.ofSeconds(60)).cachePublic().sMaxAge(Duration.ofSeconds(60));

    private final BuyerCouponApi promotions;

    PromotionDetailController(BuyerCouponApi promotions) {
        this.promotions = promotions;
    }

    record TierItem(CouponController.CouponMoney threshold, CouponController.CouponMoney discount) {}

    record FreeShippingItem(CouponController.CouponMoney threshold, List<String> shippingMethods) {}

    record GiftOptionItem(String offerId, String quantity) {}

    /** @param threshold AMOUNT 为金额、QUANTITY 为件数（字符串） */
    record GiftItem(
            String trigger,
            String threshold,
            boolean repeatable,
            int perOrderMax,
            int chooseCount,
            Integer perBuyerLimit,
            List<GiftOptionItem> pool,
            String returnPolicyText) {}

    /** @param allItems true = 不限商品（排除项仍生效） */
    record ScopeItem(
            boolean allItems,
            List<String> categoryIds,
            List<String> brandIds,
            List<String> productIds,
            List<String> excludeProductIds,
            List<String> fulfillmentTypes,
            boolean includeServices) {}

    /**
     * @param label 买家可见的活动说明（与活动标签同一文案）
     * @param endAt 为空表示长期有效
     * @param qualifyingItemsPath 适用商品列表（搜索按活动筛选）
     */
    record PromotionDetailResponse(
            String promotionId,
            String type,
            String label,
            Instant startAt,
            Instant endAt,
            List<TierItem> tiers,
            FreeShippingItem freeShipping,
            GiftItem gift,
            boolean includeSalePrice,
            ScopeItem scope,
            String termsVersion,
            String qualifyingItemsPath) {}

    @Operation(summary = "活动详情（公开，CDN 60 秒）：规则、满减阶梯、包邮门槛、买赠与适用范围；未生效或不存在 404 PROMO_PROMOTION_NOT_FOUND")
    @GetMapping("/{promotionId:\\d+}")
    ResponseEntity<PromotionDetailResponse> detail(@PathVariable long promotionId) {
        BuyerCouponApi.PromotionDetailView v = promotions
                .promotionDetail(promotionId)
                .orElseThrow(() -> new BizException(PromotionError.PROMO_PROMOTION_NOT_FOUND));
        return ResponseEntity.ok().cacheControl(PUBLIC_60S).body(of(v));
    }

    static PromotionDetailResponse of(BuyerCouponApi.PromotionDetailView v) {
        var s = v.scope();
        var g = v.gift();
        return new PromotionDetailResponse(
                String.valueOf(v.promotionId()),
                v.type().name(),
                v.label(),
                v.startAt(),
                v.endAt(),
                v.tiers().stream()
                        .map(t -> new TierItem(
                                CouponController.CouponMoney.of(t.threshold()),
                                CouponController.CouponMoney.of(t.discount())))
                        .toList(),
                v.freeShipping() == null
                        ? null
                        : new FreeShippingItem(
                                CouponController.CouponMoney.of(v.freeShipping().threshold()),
                                v.freeShipping().shippingMethods() == null
                                        ? List.of()
                                        : v.freeShipping().shippingMethods().stream()
                                                .sorted()
                                                .toList()),
                g == null
                        ? null
                        : new GiftItem(
                                g.trigger() == null ? null : g.trigger().name(),
                                g.threshold() == null
                                        ? null
                                        : g.threshold().stripTrailingZeros().toPlainString(),
                                g.repeatable(),
                                g.perOrderMax(),
                                g.chooseCount(),
                                g.perBuyerLimit(),
                                g.pool().stream()
                                        .map(o -> new GiftOptionItem(
                                                String.valueOf(o.offerId()),
                                                o.qtyPerSet() == null
                                                        ? "1"
                                                        : o.qtyPerSet().toString()))
                                        .toList(),
                                g.returnPolicyText()),
                v.includeSalePrice(),
                new ScopeItem(
                        s.allItems(),
                        ids(s.categoryIds()),
                        ids(s.brandIds()),
                        ids(s.productIds()),
                        ids(s.excludeProductIds()),
                        s.fulfillmentTypes().stream().sorted().toList(),
                        s.includeServices()),
                v.termsVersion(),
                "/search?promotion=" + v.promotionId());
    }

    private static List<String> ids(java.util.Set<Long> ids) {
        return ids.stream().sorted().map(String::valueOf).toList();
    }
}
