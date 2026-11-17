package com.yuanyuan.web.admin.analytics;

import com.yuanyuan.analytics.api.ShortLinkAdminApi;
import com.yuanyuan.analytics.api.ShortLinkAdminApi.CreateShortLinkCommand;
import com.yuanyuan.analytics.api.ShortLinkAdminApi.ShortLinkView;
import com.yuanyuan.common.web.auth.Auth;
import com.yuanyuan.common.web.auth.RequirePermission;
import com.yuanyuan.common.web.auth.SessionPrincipal;
import com.yuanyuan.user.api.Permissions;
import com.yuanyuan.web.admin.trade.AdminIdempotency;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import java.time.Instant;
import java.util.List;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 短链管理（平台 SPI 计划 K1；引流页「来源归因」2）：目标只能是本站买家站页面（否则 ANA_TARGET_NOT_ALLOWED）；新建带 Idempotency-Key。
 * 菜单页面在 K3。
 */
@Tag(name = "admin-analytics")
@RestController
@RequestMapping("/api/admin/v1/analytics/short-links")
class ShortLinkAdminController {

    private final ShortLinkAdminApi links;
    private final AdminIdempotency idempotency;

    ShortLinkAdminController(ShortLinkAdminApi links, AdminIdempotency idempotency) {
        this.links = links;
        this.idempotency = idempotency;
    }

    /**
     * @param targetUrl 本站买家站页面的完整地址（https://www.{基础域名}/…）
     * @param utmSource 等四项：跳转时拼到目标地址（目标地址已有同名参数时以目标地址为准）
     */
    record CreateShortLinkRequest(
            String targetUrl,
            String utmSource,
            String utmMedium,
            String utmCampaign,
            String utmContent,
            String variantId,
            String campaignId) {}

    /** id 等 64 位整数以字符串返回（前端 number 精度）。 */
    record ShortLinkResponse(
            String id,
            String code,
            String shortUrl,
            String targetUrl,
            String resolvedUrl,
            String utmSource,
            String utmMedium,
            String utmCampaign,
            String utmContent,
            String variantId,
            String campaignId,
            String status,
            long clicks,
            long botClicks,
            String createdBy,
            Instant createdAt) {

        static ShortLinkResponse of(ShortLinkView v) {
            return new ShortLinkResponse(
                    String.valueOf(v.id()),
                    v.code(),
                    v.shortUrl(),
                    v.targetUrl(),
                    v.resolvedUrl(),
                    v.utmSource(),
                    v.utmMedium(),
                    v.utmCampaign(),
                    v.utmContent(),
                    v.variantId() == null ? null : String.valueOf(v.variantId()),
                    v.campaignId() == null ? null : String.valueOf(v.campaignId()),
                    v.status(),
                    v.clicks(),
                    v.botClicks(),
                    String.valueOf(v.createdBy()),
                    v.createdAt());
        }
    }

    @Operation(
            operationId = "analyticsCreateShortLink",
            summary = "新建短链（目标须为本站页面，否则 ANA_TARGET_NOT_ALLOWED；Idempotency-Key 防重试重复建）")
    @PostMapping
    @RequirePermission(Permissions.ANALYTICS_LINK)
    ShortLinkResponse create(
            @RequestBody CreateShortLinkRequest req,
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
            HttpServletRequest http) {
        SessionPrincipal p = Auth.admin(http);
        return idempotency.run(
                "admin:" + p.accountId(),
                "analytics.short-link.create",
                idempotencyKey,
                req,
                ShortLinkResponse.class,
                () -> ShortLinkResponse.of(links.create(new CreateShortLinkCommand(
                        req.targetUrl(),
                        req.utmSource(),
                        req.utmMedium(),
                        req.utmCampaign(),
                        req.utmContent(),
                        id(req.variantId()),
                        id(req.campaignId()),
                        p.accountId()))));
    }

    @Operation(operationId = "analyticsListShortLinks", summary = "最近的短链（按创建倒序，默认 100 条、最多 500），带累计点击")
    @GetMapping
    @RequirePermission(Permissions.ANALYTICS_LINK)
    List<ShortLinkResponse> list(@RequestParam(required = false) Integer limit) {
        return links.list(limit == null ? 100 : limit).stream()
                .map(ShortLinkResponse::of)
                .toList();
    }

    @Operation(operationId = "analyticsDisableShortLink", summary = "停用短链（幂等；停用后跳转到首页、不计点击）")
    @PostMapping("/{id}/disable")
    @RequirePermission(Permissions.ANALYTICS_LINK)
    ShortLinkResponse disable(@PathVariable long id) {
        return ShortLinkResponse.of(links.disable(id));
    }

    private static Long id(String v) {
        if (v == null || v.isBlank()) {
            return null;
        }
        try {
            return Long.parseLong(v.strip());
        } catch (NumberFormatException e) {
            throw new com.yuanyuan.common.BizException(com.yuanyuan.common.CommonError.COMMON_INVALID_ARGUMENT);
        }
    }
}
