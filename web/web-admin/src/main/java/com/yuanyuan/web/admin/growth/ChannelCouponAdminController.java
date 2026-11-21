package com.yuanyuan.web.admin.growth;

import com.yuanyuan.common.web.auth.Auth;
import com.yuanyuan.common.web.auth.RequirePermission;
import com.yuanyuan.common.web.auth.SessionPrincipal;
import com.yuanyuan.growth.api.ChannelCouponApi;
import com.yuanyuan.growth.api.ChannelCouponApi.ChannelCouponView;
import com.yuanyuan.user.api.AuditApi;
import com.yuanyuan.user.api.Permissions;
import com.yuanyuan.web.admin.trade.AdminIdempotency;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 渠道券码（平台 SPI 计划 G4；帖子编辑页「渠道券」区块）。查看 growth:read，生成 growth:edit（只在草稿状态，码写进各变体文案；写审计
 * growth:post:coupon）。码由营销中心按券模板生成（每个变体一个公开码，总次数上限、每人限 1）。
 */
@Tag(name = "admin-growth-coupon")
@RestController
@RequestMapping("/api/admin/v1/growth/posts/{postId}/coupons")
class ChannelCouponAdminController {

    private final ChannelCouponApi coupons;
    private final AuditApi audit;
    private final AdminIdempotency idempotency;

    ChannelCouponAdminController(ChannelCouponApi coupons, AuditApi audit, AdminIdempotency idempotency) {
        this.coupons = coupons;
        this.audit = audit;
        this.idempotency = idempotency;
    }

    record GrwChannelCoupon(
            String variantId,
            String platform,
            String templateId,
            String code,
            String batchNo,
            Integer maxRedemptions,
            long redemptions,
            long ordersUsed) {}

    record GrwChannelCoupons(List<GrwChannelCoupon> items) {}

    /** @param templateId 券模板（空 = 帖子所属活动的券规则） */
    record GrwIssueCouponRequest(int version, String templateId) {}

    @Operation(operationId = "growthCouponList", summary = "帖子各变体的渠道券码与使用次数")
    @GetMapping
    @RequirePermission(Permissions.GROWTH_READ)
    GrwChannelCoupons list(@PathVariable String postId) {
        return new GrwChannelCoupons(coupons.ofPost(PostAdminController.id(postId)).stream()
                .map(ChannelCouponAdminController::of)
                .toList());
    }

    @Operation(operationId = "growthCouponIssue", summary = "为各变体生成渠道券码并写进文案（只在草稿；已有的不重复生成）")
    @PostMapping
    @RequirePermission(Permissions.GROWTH_EDIT)
    GrwChannelCoupons issue(
            @PathVariable String postId,
            @RequestBody GrwIssueCouponRequest req,
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
            HttpServletRequest http) {
        SessionPrincipal p = Auth.admin(http);
        return idempotency.run(
                "admin:" + p.accountId(),
                "growth.admin.post.coupon",
                idempotencyKey,
                Map.of("postId", postId, "body", req),
                GrwChannelCoupons.class,
                () -> {
                    List<GrwChannelCoupon> out = coupons
                            .issueForPost(new ChannelCouponApi.IssueCouponCommand(
                                    PostAdminController.id(postId),
                                    req.version(),
                                    PostAdminController.optId(req.templateId()),
                                    p.accountId()))
                            .stream()
                            .map(ChannelCouponAdminController::of)
                            .toList();
                    Map<String, Object> detail = new LinkedHashMap<>();
                    detail.put("templateId", req.templateId());
                    detail.put("codes", out.size());
                    audit.record(new AuditApi.AuditRecordCommand(
                            null,
                            "ADMIN",
                            p.accountId(),
                            1L,
                            "growth:post:coupon",
                            "GRW_POST",
                            postId,
                            detail,
                            null,
                            http.getRemoteAddr()));
                    return new GrwChannelCoupons(out);
                });
    }

    static GrwChannelCoupon of(ChannelCouponView v) {
        return new GrwChannelCoupon(
                String.valueOf(v.variantId()),
                v.platform() == null ? null : v.platform().name(),
                String.valueOf(v.templateId()),
                v.code(),
                v.batchNo(),
                v.maxRedemptions(),
                v.redemptions(),
                v.ordersUsed());
    }
}
