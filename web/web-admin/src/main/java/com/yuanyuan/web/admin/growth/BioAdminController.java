package com.yuanyuan.web.admin.growth;

import com.yuanyuan.common.web.auth.Auth;
import com.yuanyuan.common.web.auth.RequirePermission;
import com.yuanyuan.common.web.auth.SessionPrincipal;
import com.yuanyuan.growth.api.BioAdminApi;
import com.yuanyuan.growth.api.BioAdminApi.BioEntryView;
import com.yuanyuan.user.api.AuditApi;
import com.yuanyuan.user.api.Permissions;
import com.yuanyuan.web.admin.trade.AdminIdempotency;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import java.time.Instant;
import java.util.LinkedHashMap;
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

/**
 * link-in-bio 条目（平台 SPI 计划 G4；页面「社媒账号 → 主页链接」）。查看 growth:read，增改 growth:edit（写审计 growth:bio:*）。
 * 自动条目由 Instagram / TikTok 帖子发布后置顶；手工条目指向商品或买家站路径，系统建一条追踪短链。
 */
@Tag(name = "admin-growth-bio")
@RestController
@RequestMapping("/api/admin/v1/growth/accounts/{accountId}/bio")
class BioAdminController {

    private final BioAdminApi bio;
    private final AuditApi audit;
    private final AdminIdempotency idempotency;

    BioAdminController(BioAdminApi bio, AuditApi audit, AdminIdempotency idempotency) {
        this.bio = bio;
        this.audit = audit;
        this.idempotency = idempotency;
    }

    record GrwBioEntry(
            String entryId,
            String accountId,
            int position,
            String title,
            String imageAssetId,
            String shortLinkId,
            String shortUrl,
            String productId,
            String variantId,
            String source,
            Instant startsAt,
            Instant endsAt,
            String status,
            boolean visible,
            int version,
            Instant createdAt) {}

    /** @param targetPath 买家站内路径（以 / 开头）；给了商品且不填路径时指向商品页 */
    record GrwCreateBioRequest(
            String title,
            String productId,
            String targetPath,
            String imageAssetId,
            Integer position,
            Instant startsAt,
            Instant endsAt) {}

    /** @param status ACTIVE / HIDDEN */
    record GrwUpdateBioRequest(
            int version, String title, Integer position, Instant startsAt, Instant endsAt, String status) {}

    @Operation(operationId = "growthBioList", summary = "账号的主页链接条目（含过期与隐藏）")
    @GetMapping
    @RequirePermission(Permissions.GROWTH_READ)
    List<GrwBioEntry> list(@PathVariable String accountId) {
        return bio.list(PostAdminController.id(accountId)).stream()
                .map(BioAdminController::of)
                .toList();
    }

    @Operation(operationId = "growthBioCreate", summary = "新建主页链接条目（建追踪短链）")
    @PostMapping
    @RequirePermission(Permissions.GROWTH_EDIT)
    GrwBioEntry create(
            @PathVariable String accountId,
            @RequestBody GrwCreateBioRequest req,
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
            HttpServletRequest http) {
        SessionPrincipal p = Auth.admin(http);
        return idempotency.run(
                "admin:" + p.accountId(),
                "growth.admin.bio.create",
                idempotencyKey,
                Map.of("accountId", accountId, "body", req),
                GrwBioEntry.class,
                () -> {
                    BioEntryView v = bio.create(new BioAdminApi.CreateBioEntryCommand(
                            PostAdminController.id(accountId),
                            req.title(),
                            PostAdminController.optId(req.productId()),
                            req.targetPath(),
                            PostAdminController.optId(req.imageAssetId()),
                            req.position(),
                            req.startsAt(),
                            req.endsAt(),
                            p.accountId()));
                    audit(p, http, "growth:bio:create", v);
                    return of(v);
                });
    }

    @Operation(operationId = "growthBioUpdate", summary = "改主页链接条目（标题、位置、起止时间、启用 / 隐藏）")
    @PutMapping("/{entryId}")
    @RequirePermission(Permissions.GROWTH_EDIT)
    GrwBioEntry update(
            @PathVariable String accountId,
            @PathVariable String entryId,
            @RequestBody GrwUpdateBioRequest req,
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
            HttpServletRequest http) {
        SessionPrincipal p = Auth.admin(http);
        return idempotency.run(
                "admin:" + p.accountId(),
                "growth.admin.bio.update",
                idempotencyKey,
                Map.of("entryId", entryId, "body", req),
                GrwBioEntry.class,
                () -> {
                    BioEntryView v = bio.update(new BioAdminApi.UpdateBioEntryCommand(
                            PostAdminController.id(entryId),
                            req.version(),
                            req.title(),
                            req.position(),
                            req.startsAt(),
                            req.endsAt(),
                            req.status(),
                            p.accountId()));
                    audit(p, http, "growth:bio:update", v);
                    return of(v);
                });
    }

    private void audit(SessionPrincipal p, HttpServletRequest http, String action, BioEntryView v) {
        Map<String, Object> detail = new LinkedHashMap<>();
        detail.put("accountId", String.valueOf(v.accountId()));
        detail.put("status", v.status());
        detail.put("position", v.position());
        detail.put("shortLinkId", String.valueOf(v.shortLinkId()));
        audit.record(new AuditApi.AuditRecordCommand(
                null,
                "ADMIN",
                p.accountId(),
                1L,
                action,
                "GRW_BIO_ENTRY",
                String.valueOf(v.entryId()),
                detail,
                null,
                http.getRemoteAddr()));
    }

    static GrwBioEntry of(BioEntryView v) {
        return new GrwBioEntry(
                String.valueOf(v.entryId()),
                String.valueOf(v.accountId()),
                v.position(),
                v.title(),
                v.imageAssetId() == null ? null : String.valueOf(v.imageAssetId()),
                String.valueOf(v.shortLinkId()),
                v.shortUrl(),
                v.productId() == null ? null : String.valueOf(v.productId()),
                v.variantId() == null ? null : String.valueOf(v.variantId()),
                v.source(),
                v.startsAt(),
                v.endsAt(),
                v.status(),
                v.visible(),
                v.version(),
                v.createdAt());
    }
}
