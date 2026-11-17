package com.yuanyuan.web.buyer.analytics;

import com.yuanyuan.analytics.api.TouchpointApi;
import com.yuanyuan.analytics.api.TouchpointApi.RecordTouchpointCommand;
import com.yuanyuan.common.BizException;
import com.yuanyuan.common.CommonError;
import com.yuanyuan.web.buyer.site.PublicRateLimiter;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import java.time.Instant;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 落地触点（引流页「来源归因」3；平台 SPI 计划 K1 步骤 5）：买家站 Next 服务端（proxy）在落地页面请求上转发 UTM 与来源主机，服务端到服务端、
 * 不带会话与 Cookie，因此不校验 CSRF（见 CsrfFilter）。浏览器的 Sec-GPC 由 proxy 原样转发，带 GPC 时不记。按 IP 与访客限频。
 */
@Tag(name = "buyer-analytics")
@RestController
@RequestMapping("/api/buyer/v1/analytics")
class TouchpointController {

    private final TouchpointApi touchpoints;
    private final PublicRateLimiter limiter;

    TouchpointController(TouchpointApi touchpoints, PublicRateLimiter limiter) {
        this.touchpoints = touchpoints;
        this.limiter = limiter;
    }

    /**
     * @param anonId 买家站 Cookie yy_aid 的值
     * @param referrerHost 来源页主机名（买家站只转发主机，不转发完整地址）
     * @param landingType HOME / PRODUCT / CATEGORY / CAMPAIGN / OTHER
     */
    record TouchpointRequest(
            String anonId,
            String utmSource,
            String utmMedium,
            String utmCampaign,
            String utmContent,
            String utmId,
            String referrerHost,
            String landingType,
            Instant occurredAt) {}

    /**
     * @param tracking 当前可被第一方追踪（开关打开且未退出）：买家站据此下发 / 保留 yy_aid
     * @param recorded 实际写入了触点
     */
    record TouchpointResponse(boolean tracking, boolean recorded) {}

    @Operation(
            operationId = "analyticsRecordTouchpoint",
            summary = "记录落地触点（买家站服务端调用）：tracking = 开关打开且未退出追踪；站内跳转或 30 分钟内同源重复时 recorded = false")
    @PostMapping("/touchpoints")
    TouchpointResponse record(
            @RequestBody TouchpointRequest req,
            @RequestHeader(value = "Sec-GPC", required = false) String secGpc,
            HttpServletRequest http) {
        if (req == null || !AnonymousVisitor.valid(req.anonId())) {
            throw new BizException(CommonError.COMMON_INVALID_ARGUMENT);
        }
        // IP 维度：买家站容器共用一个较高阈值的桶，外部直接调用者按各自 IP 计
        limiter.check(PublicRateLimiter.TOUCHPOINT, http.getRemoteAddr(), "aid:" + req.anonId());
        TouchpointApi.RecordResult r = touchpoints.record(new RecordTouchpointCommand(
                req.anonId(),
                null,
                req.utmSource(),
                req.utmMedium(),
                req.utmCampaign(),
                req.utmContent(),
                req.utmId(),
                req.referrerHost(),
                req.landingType(),
                req.occurredAt(),
                "1".equals(secGpc == null ? null : secGpc.strip())));
        return new TouchpointResponse(r.tracking(), r.recorded());
    }
}
