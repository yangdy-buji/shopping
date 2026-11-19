package com.yuanyuan.web.buyer.analytics;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 买家站浏览事件的访客标识（平台 SPI 计划 K2 步骤 9）：yy_aid 是 HttpOnly Cookie，前端读不到；买家站在已同意分析、要向 PostHog 发浏览事件时调用一次，
 * 用同一个匿名 id 作 distinct_id（与服务端事件、登录关联一致）。只回显请求自带的 Cookie，不生成、不写 Cookie；响应不缓存。
 */
@Tag(name = "buyer-analytics")
@RestController
@RequestMapping("/api/buyer/v1/analytics")
class AnalyticsAidController {

    /** @param anonId 请求 Cookie 里的匿名访客 id；没有或格式不对为 null（前端此时不发浏览事件） */
    record AidResponse(String anonId) {}

    @Operation(operationId = "analyticsAid", summary = "当前浏览器的匿名访客 id（yy_aid，只回显请求 Cookie；不缓存）")
    @GetMapping("/aid")
    ResponseEntity<AidResponse> aid(HttpServletRequest http) {
        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore().cachePrivate())
                .body(new AidResponse(AnonymousVisitor.of(http)));
    }
}
