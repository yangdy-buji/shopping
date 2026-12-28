package com.yuanyuan.web.buyer.trade;

import com.yuanyuan.common.web.ClientHeaders;
import com.yuanyuan.common.web.auth.Auth;
import com.yuanyuan.common.web.auth.BuyerOnly;
import com.yuanyuan.fulfillment.api.BuyerPickupApi;
import com.yuanyuan.trade.api.BuyerOrderApi;
import com.yuanyuan.web.buyer.site.PublicRateLimiter;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** 门店自提的取货码与扫包裹标签自助取件（变更 cn-#144，设计 24 页 §5.4.1）。都要登录，响应不缓存。 */
@Tag(name = "buyer-pickup")
@RestController
@RequestMapping("/api/buyer/v1")
@BuyerOnly
class PickupController {

    private final BuyerPickupApi pickups;
    private final BuyerOrderApi orders;
    private final PublicRateLimiter limiter;

    PickupController(BuyerPickupApi pickups, BuyerOrderApi orders, PublicRateLimiter limiter) {
        this.pickups = pickups;
        this.orders = orders;
        this.limiter = limiter;
    }

    @Operation(summary = "取货码：动态二维码内容（约 90 秒有效，页面每 60 秒刷新）与 8 位数字码；只在可取货时返回，否则 FUL_PICKUP_NOT_ALLOWED")
    @GetMapping("/orders/{orderNo}/pickup-code")
    PickupResponses.PickupCodeResponse code(
            @PathVariable String orderNo, HttpServletRequest http, HttpServletResponse res) {
        long userId = Auth.buyer(http).accountId();
        orders.requireNotDeleted(userId, orderNo);
        res.setHeader("Cache-Control", "no-store");
        return PickupResponses.PickupCodeResponse.of(pickups.code(userId, orderNo));
    }

    @Operation(
            summary = "扫包裹标签后查看本人的包裹（不出库）；不是本人的 FUL_PICKUP_NOT_YOURS，标签无效 FUL_PICKUP_LABEL_INVALID。"
                    + "block 不为空表示现在不能自助取走")
    @GetMapping("/pickups/{token}")
    PickupResponses.ScannedPickupResponse scan(
            @PathVariable String token, HttpServletRequest http, HttpServletResponse res) {
        long userId = limited(http);
        res.setHeader("Cache-Control", "no-store");
        return PickupResponses.ScannedPickupResponse.of(pickups.scan(userId, token));
    }

    @Operation(summary = "确认取走：出库并完成交货；重复确认返回同一结果；不能自助取走时 FUL_PICKUP_NOT_ALLOWED")
    @PostMapping("/pickups/{token}/confirm")
    PickupResponses.ScannedPickupResponse confirm(
            @PathVariable String token, HttpServletRequest http, HttpServletResponse res) {
        long userId = limited(http);
        res.setHeader("Cache-Control", "no-store");
        String agent = http.getHeader("User-Agent");
        String device = ClientHeaders.clientType(http) + (agent == null ? "" : " " + agent);
        return PickupResponses.ScannedPickupResponse.of(pickups.confirm(userId, token, device));
    }

    private long limited(HttpServletRequest http) {
        long userId = Auth.buyer(http).accountId();
        limiter.check(PublicRateLimiter.PICKUP_SCAN, http.getRemoteAddr(), String.valueOf(userId));
        return userId;
    }
}
