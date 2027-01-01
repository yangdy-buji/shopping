package com.yuanyuan.web.buyer.trade;

import com.yuanyuan.common.web.auth.Auth;
import com.yuanyuan.common.web.auth.BuyerOnly;
import com.yuanyuan.fulfillment.api.BuyerInstantApi;
import com.yuanyuan.trade.api.BuyerOrderApi;
import com.yuanyuan.web.buyer.site.PublicRateLimiter;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** 同城即时配送的骑手信息（变更 cn-#170）。向配送公司现查，所以限次、不缓存；进度在订单详情的 instant。 */
@Tag(name = "buyer-instant")
@RestController
@RequestMapping("/api/buyer/v1")
@BuyerOnly
class InstantOrderController {

    private final BuyerInstantApi instants;
    private final BuyerOrderApi orders;
    private final PublicRateLimiter limiter;

    InstantOrderController(BuyerInstantApi instants, BuyerOrderApi orders, PublicRateLimiter limiter) {
        this.instants = instants;
        this.orders = orders;
        this.limiter = limiter;
    }

    @Operation(summary = "骑手姓名、电话与位置：骑手接单后到送达前有；没有时 found = false。买家点“联系骑手”时才调，不要轮询")
    @GetMapping("/orders/{orderNo}/rider")
    InstantResponses.InstantRiderResponse orderRider(
            @PathVariable String orderNo, HttpServletRequest http, HttpServletResponse res) {
        long userId = Auth.buyer(http).accountId();
        limiter.check(PublicRateLimiter.ORDER_RIDER, http.getRemoteAddr(), String.valueOf(userId));
        orders.requireNotDeleted(userId, orderNo);
        res.setHeader("Cache-Control", "no-store");
        return InstantResponses.InstantRiderResponse.of(instants.rider(userId, orderNo));
    }
}
