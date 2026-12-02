package com.yuanyuan.web.admin.growth;

import com.yuanyuan.common.BizException;
import com.yuanyuan.common.Money;
import com.yuanyuan.common.site.SiteContext;
import com.yuanyuan.common.web.auth.Auth;
import com.yuanyuan.common.web.auth.RequirePermission;
import com.yuanyuan.common.web.auth.SessionPrincipal;
import com.yuanyuan.growth.api.CampaignApi;
import com.yuanyuan.growth.api.CampaignApi.CampaignView;
import com.yuanyuan.growth.api.GrowthError;
import com.yuanyuan.user.api.Permissions;
import com.yuanyuan.web.admin.trade.AdminIdempotency;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** 引流活动（平台 SPI 计划 G2；页面「营销与导购 → 引流活动」）。查看 growth:read，增改 growth:edit；编码即 utm_campaign，建后不能改。 */
@Tag(name = "admin-growth-campaign")
@RestController
@RequestMapping("/api/admin/v1/growth/campaigns")
class CampaignAdminController {

    private final CampaignApi campaigns;
    private final AdminIdempotency idempotency;

    CampaignAdminController(CampaignApi campaigns, AdminIdempotency idempotency) {
        this.campaigns = campaigns;
        this.idempotency = idempotency;
    }

    /** @param budget 美元（可空） */
    record GrwCampaign(
            String campaignId,
            String code,
            String name,
            Instant startAt,
            Instant endAt,
            String couponRuleId,
            BigDecimal budget,
            String status,
            int version,
            Instant createdAt,
            Instant updatedAt) {
        static GrwCampaign of(CampaignView c) {
            return new GrwCampaign(
                    String.valueOf(c.campaignId()),
                    c.code(),
                    c.name(),
                    c.startAt(),
                    c.endAt(),
                    c.couponRuleId() == null ? null : String.valueOf(c.couponRuleId()),
                    c.budget() == null ? null : c.budget().amount(),
                    c.status(),
                    c.version(),
                    c.createdAt(),
                    c.updatedAt());
        }
    }

    record GrwSaveCampaignRequest(
            String code,
            String name,
            Instant startAt,
            Instant endAt,
            String couponRuleId,
            BigDecimal budget,
            String status,
            Integer version) {}

    @Operation(operationId = "growthCampaigns", summary = "引流活动列表")
    @GetMapping
    @RequirePermission(Permissions.GROWTH_READ)
    List<GrwCampaign> list() {
        return campaigns.list().stream().map(GrwCampaign::of).toList();
    }

    @Operation(operationId = "growthCreateCampaign", summary = "新建活动（编码 [a-z0-9_]{3,40}，即 utm_campaign）")
    @PostMapping
    @RequirePermission(Permissions.GROWTH_EDIT)
    GrwCampaign create(
            @RequestBody GrwSaveCampaignRequest req,
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
            HttpServletRequest http) {
        SessionPrincipal p = Auth.admin(http);
        return idempotency.run(
                "admin:" + p.accountId(),
                "growth.admin.campaign.create",
                idempotencyKey,
                req,
                GrwCampaign.class,
                () -> GrwCampaign.of(campaigns.create(command(req, p))));
    }

    @Operation(operationId = "growthUpdateCampaign", summary = "修改活动（编码不能改）")
    @PutMapping("/{campaignId}")
    @RequirePermission(Permissions.GROWTH_EDIT)
    GrwCampaign update(
            @PathVariable String campaignId,
            @RequestBody GrwSaveCampaignRequest req,
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
            HttpServletRequest http) {
        SessionPrincipal p = Auth.admin(http);
        if (req.version() == null) {
            throw new BizException(GrowthError.GRW_INVALID);
        }
        return idempotency.run(
                "admin:" + p.accountId(),
                "growth.admin.campaign.update",
                idempotencyKey,
                Map.of("campaignId", campaignId, "body", req),
                GrwCampaign.class,
                () -> GrwCampaign.of(
                        campaigns.update(PostAdminController.id(campaignId), req.version(), command(req, p))));
    }

    private static CampaignApi.SaveCampaignCommand command(GrwSaveCampaignRequest req, SessionPrincipal p) {
        return new CampaignApi.SaveCampaignCommand(
                req.code(),
                req.name(),
                req.startAt(),
                req.endAt(),
                PostAdminController.optId(req.couponRuleId()),
                req.budget() == null ? null : Money.of(req.budget(), SiteContext.currency()),
                req.status(),
                p.accountId());
    }
}
