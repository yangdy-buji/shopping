package com.yuanyuan.web.admin.growth;

import com.yuanyuan.common.web.auth.Auth;
import com.yuanyuan.common.web.auth.RequirePermission;
import com.yuanyuan.common.web.auth.SessionPrincipal;
import com.yuanyuan.growth.api.AccountLinkApi;
import com.yuanyuan.growth.api.AccountLinkApi.AccountLinkView;
import com.yuanyuan.growth.api.AccountLinkApi.ConnectLinkView;
import com.yuanyuan.growth.api.Platform;
import com.yuanyuan.growth.api.PublishAdminApi;
import com.yuanyuan.growth.api.PublishAdminApi.PublishStatusView;
import com.yuanyuan.growth.api.PublishAdminApi.VariantPublishResult;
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
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 社媒发布（平台 SPI 计划 G3）：账号在聚合发布服务上的授权（连接链接、回调、同步；令牌由聚合服务保管，不经平台）、发布开关状态、人工发布登记。
 * 查看 growth:read；授权 growth:account（敏感，写审计）；人工发布登记 growth:edit（写审计）。
 */
@Tag(name = "admin-growth-publish")
@RestController
@RequestMapping("/api/admin/v1/growth")
class GrowthPublishAdminController {

    private final AccountLinkApi links;
    private final PublishAdminApi publish;
    private final AuditApi audit;
    private final AdminIdempotency idempotency;

    GrowthPublishAdminController(
            AccountLinkApi links, PublishAdminApi publish, AuditApi audit, AdminIdempotency idempotency) {
        this.links = links;
        this.publish = publish;
        this.audit = audit;
        this.idempotency = idempotency;
    }

    /**
     * @param status NONE / LINKED / NEEDS_REAUTH / UNLINKED
     * @param accountRef 聚合服务侧的账号引用（不是令牌）
     */
    record GrwAccountLink(
            String providerCode,
            String providerName,
            boolean primary,
            boolean available,
            String status,
            String accountRef,
            String handle,
            Instant linkedAt,
            Instant checkedAt,
            String lastError) {
        static GrwAccountLink of(AccountLinkView v) {
            return new GrwAccountLink(
                    v.providerCode(),
                    v.providerName(),
                    v.primary(),
                    v.available(),
                    v.status(),
                    v.accountRef(),
                    v.handle(),
                    v.linkedAt(),
                    v.checkedAt(),
                    v.lastError());
        }
    }

    /** 授权页面地址：支持回调的（Zernio）授权后自动回到社媒账号页完成；后台页面（Ayrshare Premium）授权后回来点「同步授权状态」。 */
    record GrwConnectLink(String url, Instant expiresAt) {}

    record GrwCompleteLinkRequest(String state, String accountRef) {}

    record GrwPublishStatus(boolean publishEnabled, List<String> platformsEnabled, List<String> providers) {}

    record GrwManualPublishedRequest(String externalUrl) {}

    record GrwManualPublished(String variantId, String publishStatus, String externalUrl) {}

    @Operation(operationId = "growthAccountLinks", summary = "社媒账号在各聚合发布服务上的授权状态（主用在前）")
    @GetMapping("/accounts/{accountId}/links")
    @RequirePermission(Permissions.GROWTH_READ)
    List<GrwAccountLink> links(@PathVariable String accountId) {
        return links.links(PostAdminController.id(accountId)).stream()
                .map(GrwAccountLink::of)
                .toList();
    }

    @Operation(operationId = "growthAccountConnectLink", summary = "取聚合发布服务的授权链接（在新窗口打开，授权后回到社媒账号页）")
    @PostMapping("/accounts/{accountId}/links/{providerCode}/connect")
    @RequirePermission(Permissions.GROWTH_ACCOUNT)
    GrwConnectLink connect(@PathVariable String accountId, @PathVariable String providerCode, HttpServletRequest http) {
        SessionPrincipal p = Auth.admin(http);
        long id = PostAdminController.id(accountId);
        ConnectLinkView v = links.connectLink(id, providerCode, p.accountId());
        audit(p, http, "growth:account:link-start", id, Map.of("provider", providerCode));
        return new GrwConnectLink(v.url(), v.expiresAt());
    }

    @Operation(operationId = "growthAccountCompleteLink", summary = "授权回来：校验 state 后与聚合发布服务同步")
    @PostMapping("/accounts/{accountId}/links/{providerCode}/complete")
    @RequirePermission(Permissions.GROWTH_ACCOUNT)
    List<GrwAccountLink> complete(
            @PathVariable String accountId,
            @PathVariable String providerCode,
            @RequestBody GrwCompleteLinkRequest req,
            HttpServletRequest http) {
        SessionPrincipal p = Auth.admin(http);
        long id = PostAdminController.id(accountId);
        List<AccountLinkView> out = links.completeLink(id, providerCode, req.state(), req.accountRef(), p.accountId());
        audit(p, http, "growth:account:link", id, summary(out));
        return out.stream().map(GrwAccountLink::of).toList();
    }

    @Operation(operationId = "growthAccountSyncLinks", summary = "与各聚合发布服务同步授权状态")
    @PostMapping("/accounts/{accountId}/links/sync")
    @RequirePermission(Permissions.GROWTH_ACCOUNT)
    List<GrwAccountLink> sync(@PathVariable String accountId, HttpServletRequest http) {
        SessionPrincipal p = Auth.admin(http);
        long id = PostAdminController.id(accountId);
        List<AccountLinkView> out = links.syncLinks(id, p.accountId());
        audit(p, http, "growth:account:link-sync", id, summary(out));
        return out.stream().map(GrwAccountLink::of).toList();
    }

    @Operation(operationId = "growthPublishStatus", summary = "社媒自动发布的开关与提供方（主用在前）")
    @GetMapping("/publish/status")
    @RequirePermission(Permissions.GROWTH_READ)
    GrwPublishStatus status() {
        PublishStatusView v = publish.status();
        return new GrwPublishStatus(
                v.publishEnabled(),
                v.platformsEnabled().stream().map(Platform::name).toList(),
                v.providers());
    }

    @Operation(operationId = "growthMarkManualPublished", summary = "登记人工已发布（新账号预热期：在平台上发出后填帖子链接）")
    @PostMapping("/variants/{variantId}/manual-published")
    @RequirePermission(Permissions.GROWTH_EDIT)
    GrwManualPublished manualPublished(
            @PathVariable String variantId,
            @RequestBody GrwManualPublishedRequest req,
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
            HttpServletRequest http) {
        SessionPrincipal p = Auth.admin(http);
        long id = PostAdminController.id(variantId);
        return idempotency.run(
                "admin:" + p.accountId(),
                "growth.admin.variant.manual-published",
                idempotencyKey,
                Map.of("variantId", variantId, "body", req),
                GrwManualPublished.class,
                () -> {
                    VariantPublishResult r = publish.markManualPublished(id, req.externalUrl(), p.accountId());
                    audit.record(new AuditApi.AuditRecordCommand(
                            null,
                            "ADMIN",
                            p.accountId(),
                            1L,
                            "growth:post:manual-published",
                            "GRW_VARIANT",
                            String.valueOf(id),
                            Map.of("status", r.publishStatus()),
                            null,
                            http.getRemoteAddr()));
                    return new GrwManualPublished(String.valueOf(r.variantId()), r.publishStatus(), r.externalUrl());
                });
    }

    private static Map<String, Object> summary(List<AccountLinkView> out) {
        Map<String, Object> m = new LinkedHashMap<>();
        out.forEach(v -> m.put(v.providerCode(), v.status()));
        return m;
    }

    private void audit(
            SessionPrincipal p, HttpServletRequest http, String action, long accountId, Map<String, ?> detail) {
        audit.record(new AuditApi.AuditRecordCommand(
                null,
                "ADMIN",
                p.accountId(),
                1L,
                action,
                "GRW_ACCOUNT",
                String.valueOf(accountId),
                new LinkedHashMap<>(detail),
                null,
                http.getRemoteAddr()));
    }
}
