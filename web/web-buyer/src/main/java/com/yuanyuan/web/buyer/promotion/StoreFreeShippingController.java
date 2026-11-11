package com.yuanyuan.web.buyer.promotion;

import com.yuanyuan.common.Money;
import com.yuanyuan.common.web.auth.PublicEndpoint;
import com.yuanyuan.promotion.api.StorePromotionApi;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.time.Duration;
import java.util.List;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 全店满额包邮（VS Mall 改版，设计变更 iteration-5 #625）：买家站公告条、首页保障条与详情页购买区据此显示
 * “Free standard shipping on orders $75+”；没有生效的全店包邮活动时 active = false，页面不显示包邮文案。
 * 放在 /api/buyer/v1/site/ 下：公开、可被 CDN 缓存 60 秒、不下发 XSRF Cookie（CsrfFilter.PUBLIC_SITE_PREFIX）。
 * 一期自营，卖家固定为平台（seller_id = 1）。
 */
@Tag(name = "buyer-site")
@RestController
@RequestMapping("/api/buyer/v1/site")
@PublicEndpoint
class StoreFreeShippingController {

    /** 一期自营：平台是唯一卖家。 */
    static final long PLATFORM_SELLER_ID = 1L;

    private static final CacheControl PUBLIC_60S =
            CacheControl.maxAge(Duration.ofSeconds(60)).cachePublic().sMaxAge(Duration.ofSeconds(60));

    private final StorePromotionApi promotions;

    StoreFreeShippingController(StorePromotionApi promotions) {
        this.promotions = promotions;
    }

    /**
     * @param active 是否有生效的全店满额包邮
     * @param threshold 门槛（金额字符串 + 币种）；active = false 时为 null
     * @param shippingMethods 适用的配送方式（如 STANDARD）；空表示不限
     */
    record FreeShippingResponse(boolean active, CouponController.CouponMoney threshold, List<String> shippingMethods) {

        static FreeShippingResponse of(StorePromotionApi.StoreFreeShippingView v) {
            if (v == null) {
                return new FreeShippingResponse(false, null, List.of());
            }
            Money t = v.threshold();
            return new FreeShippingResponse(
                    true,
                    CouponController.CouponMoney.of(t),
                    v.shippingMethods().stream().sorted().toList());
        }
    }

    @Operation(summary = "全店满额包邮门槛（公开，CDN 60 秒；没有生效活动时 active = false）")
    @GetMapping("/free-shipping")
    ResponseEntity<FreeShippingResponse> freeShipping() {
        FreeShippingResponse body = FreeShippingResponse.of(
                promotions.storeFreeShipping(PLATFORM_SELLER_ID).orElse(null));
        return ResponseEntity.ok().cacheControl(PUBLIC_60S).body(body);
    }
}
