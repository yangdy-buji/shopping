package com.yuanyuan.web.admin.growth;

import com.yuanyuan.common.Money;
import com.yuanyuan.common.web.auth.RequirePermission;
import com.yuanyuan.growth.api.Platform;
import com.yuanyuan.growth.api.PostPerformanceApi;
import com.yuanyuan.growth.api.PostPerformanceApi.AttributionModel;
import com.yuanyuan.growth.api.PostPerformanceApi.Metrics;
import com.yuanyuan.growth.api.PostPerformanceApi.PerformanceQuery;
import com.yuanyuan.growth.api.PostPerformanceApi.VariantPerformance;
import com.yuanyuan.user.api.Permissions;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Locale;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 帖子效果报表（平台 SPI 计划 G4；页面「社媒帖子 → 帖子效果」）：按帖子 / 变体看曝光、互动、点击、访问、订单、销售额、毛利与渠道券码使用。
 * 查看 growth:read。日期为洛杉矶业务日（含两端）；模型缺省最后一次非直接访问。金额为字符串（两位小数），64 位 id 以字符串返回。
 */
@Tag(name = "admin-growth-performance")
@RestController
@RequestMapping("/api/admin/v1/growth/performance")
class PostPerformanceAdminController {

    private final PostPerformanceApi performance;

    PostPerformanceAdminController(PostPerformanceApi performance) {
        this.performance = performance;
    }

    /** @param margin 没有已发货且成本入账的订单时为空 */
    record GrwPerfMetrics(
            long impressions,
            long engagements,
            long platformClicks,
            long saves,
            long linkClicks,
            long sessions,
            String orders,
            String revenue,
            String margin,
            String currency,
            long couponRedemptions,
            long couponOrders) {}

    record GrwPerfVariant(
            String variantId,
            String postId,
            String platform,
            String accountId,
            String utmContent,
            String publishStatus,
            Instant publishedAt,
            String externalUrl,
            String couponCode,
            GrwPerfMetrics metrics) {}

    record GrwPerfPost(
            String postId,
            String title,
            String topic,
            String status,
            String campaignId,
            String campaignCode,
            List<String> productIds,
            Instant firstPublishedAt,
            GrwPerfMetrics metrics,
            List<GrwPerfVariant> variants) {}

    @Operation(operationId = "growthPostPerformance", summary = "帖子效果（每个帖子一行，带各变体）")
    @GetMapping
    @RequirePermission(Permissions.GROWTH_READ)
    List<GrwPerfPost> byPost(
            @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
            @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to,
            @RequestParam(required = false) String model,
            @RequestParam(required = false) String campaignId,
            @RequestParam(required = false) String platform,
            @RequestParam(required = false) String productId) {
        return performance.byPost(query(from, to, model, campaignId, platform, productId)).stream()
                .map(p -> new GrwPerfPost(
                        String.valueOf(p.postId()),
                        p.title(),
                        p.topic(),
                        p.status().name(),
                        p.campaignId() == null ? null : String.valueOf(p.campaignId()),
                        p.campaignCode(),
                        p.productIds().stream().map(String::valueOf).toList(),
                        p.firstPublishedAt(),
                        metrics(p.metrics()),
                        p.variants().stream()
                                .map(PostPerformanceAdminController::variant)
                                .toList()))
                .toList();
    }

    static PerformanceQuery query(
            LocalDate from, LocalDate to, String model, String campaignId, String platform, String productId) {
        AttributionModel m = null;
        if (model != null && !model.isBlank()) {
            try {
                m = AttributionModel.valueOf(model.strip().toUpperCase(Locale.ROOT));
            } catch (IllegalArgumentException e) {
                throw new com.yuanyuan.common.BizException(com.yuanyuan.growth.api.GrowthError.GRW_INVALID);
            }
        }
        Platform p = platform == null || platform.isBlank() ? null : Platform.parse(platform);
        if (platform != null && !platform.isBlank() && p == null) {
            throw new com.yuanyuan.common.BizException(com.yuanyuan.growth.api.GrowthError.GRW_PLATFORM_INVALID);
        }
        return new PerformanceQuery(
                from, to, m, PostAdminController.optId(campaignId), p, PostAdminController.optId(productId));
    }

    static GrwPerfVariant variant(VariantPerformance v) {
        return new GrwPerfVariant(
                String.valueOf(v.variantId()),
                String.valueOf(v.postId()),
                v.platform() == null ? null : v.platform().name(),
                v.accountId() == null ? null : String.valueOf(v.accountId()),
                v.utmContent(),
                v.publishStatus(),
                v.publishedAt(),
                v.externalUrl(),
                v.couponCode(),
                metrics(v.metrics()));
    }

    static GrwPerfMetrics metrics(Metrics m) {
        return new GrwPerfMetrics(
                m.impressions(),
                m.engagements(),
                m.platformClicks(),
                m.saves(),
                m.linkClicks(),
                m.sessions(),
                m.orders().stripTrailingZeros().toPlainString(),
                amount(m.revenue()),
                m.margin() == null ? null : amount(m.margin()),
                m.revenue().currency().getCurrencyCode(),
                m.couponRedemptions(),
                m.couponOrders());
    }

    private static String amount(Money m) {
        return m.amount().setScale(2, java.math.RoundingMode.HALF_UP).toPlainString();
    }
}
