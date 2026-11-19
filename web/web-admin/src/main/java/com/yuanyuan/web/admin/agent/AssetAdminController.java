package com.yuanyuan.web.admin.agent;

import com.yuanyuan.agent.api.AgentError;
import com.yuanyuan.agent.api.AssetApi;
import com.yuanyuan.agent.api.AssetApi.AssetFilter;
import com.yuanyuan.agent.api.AssetApi.AssetUsageView;
import com.yuanyuan.agent.api.AssetApi.AssetView;
import com.yuanyuan.agent.api.AssetApi.LicenseChange;
import com.yuanyuan.agent.api.AssetApi.SetLicenseCommand;
import com.yuanyuan.agent.api.ContentGuardApi;
import com.yuanyuan.agent.api.ContentGuardApi.ContentCheckRequest;
import com.yuanyuan.agent.api.ContentGuardApi.ContentCheckResult;
import com.yuanyuan.agent.api.LicenseScope;
import com.yuanyuan.common.BizException;
import com.yuanyuan.common.PageResult;
import com.yuanyuan.common.i18n.ShopMessages;
import com.yuanyuan.common.web.auth.Auth;
import com.yuanyuan.common.web.auth.RequirePermission;
import com.yuanyuan.common.web.auth.SessionPrincipal;
import com.yuanyuan.growth.api.PostAdminApi;
import com.yuanyuan.user.api.AuditApi;
import com.yuanyuan.user.api.Permissions;
import com.yuanyuan.web.admin.trade.AdminIdempotency;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import java.time.Instant;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 公共素材库与内容红线检查（平台 SPI 计划 G1，变更 platform-spi #700–#719；页面「营销与导购 → 素材库」）。权限 agent:asset；
 * 改授权带 Idempotency-Key 并写审计（涉及版权）。内容检查无副作用，违规说明按请求语言出文案（后台中文）。
 */
@Tag(name = "admin-agent-asset")
@RestController
@RequestMapping("/api/admin/v1/agent")
class AssetAdminController {

    private final AssetApi assets;
    private final ContentGuardApi guard;
    private final AuditApi audit;
    private final AdminIdempotency idempotency;
    private final ShopMessages messages;
    private final PostAdminApi posts;

    AssetAdminController(
            AssetApi assets,
            ContentGuardApi guard,
            AuditApi audit,
            AdminIdempotency idempotency,
            ShopMessages messages,
            PostAdminApi posts) {
        this.assets = assets;
        this.guard = guard;
        this.audit = audit;
        this.idempotency = idempotency;
        this.messages = messages;
        this.posts = posts;
    }

    // ---------------------------------------------------------------- DTO（64 位 id 以字符串返回）

    record AgtAssetResponse(
            String assetId,
            String type,
            String sourceUrl,
            String s3Key,
            Integer width,
            Integer height,
            String source,
            String sourceRef,
            List<String> licenseScopes,
            String licenseNote,
            Instant licenseExpiresAt,
            String productId,
            String status,
            int usageCount,
            int version,
            Instant createdAt,
            Instant updatedAt) {
        static AgtAssetResponse of(AssetView v) {
            return new AgtAssetResponse(
                    String.valueOf(v.assetId()),
                    v.type(),
                    v.sourceUrl(),
                    v.s3Key(),
                    v.width(),
                    v.height(),
                    v.source(),
                    v.sourceRef(),
                    v.licenseScopes().stream().sorted().map(Enum::name).toList(),
                    v.licenseNote(),
                    v.licenseExpiresAt(),
                    v.productId() == null ? null : String.valueOf(v.productId()),
                    v.status(),
                    v.usageCount(),
                    v.version(),
                    v.createdAt(),
                    v.updatedAt());
        }
    }

    record AgtAssetPage(List<AgtAssetResponse> items, long total, int page, int size) {}

    record AgtAssetUsage(String assetId, String refType, String refId, String usage, Instant createdAt) {
        static AgtAssetUsage of(AssetUsageView u) {
            return new AgtAssetUsage(
                    String.valueOf(u.assetId()),
                    u.refType(),
                    u.refId(),
                    u.usage().name(),
                    u.createdAt());
        }
    }

    /**
     * @param licenseScopes SITE / SOCIAL_ORGANIC / SOCIAL_PAID / FEED 的子集（可空列表）
     * @param revoked true 撤销（REVOKED），false 恢复（ACTIVE）
     */
    record AgtSetLicenseRequest(
            List<String> licenseScopes, String licenseNote, Instant licenseExpiresAt, boolean revoked, int version) {}

    /** @param affected 不再被授权覆盖的引用（帖子变体等，调用方据此处理未发布的帖子） */
    record AgtLicenseChangeResponse(AgtAssetResponse asset, List<AgtAssetUsage> affected) {}

    record AgtContentCheckRequest(String text) {}

    /** @param message 违规说明（按请求语言） */
    record AgtViolation(
            String code, String ruleCode, String matched, int start, int end, String messageKey, String message) {}

    record AgtContentCheckResponse(
            boolean passed, List<AgtViolation> violations, boolean redLinesApplied, int ruleVersion) {}

    // ---------------------------------------------------------------- 素材

    @Operation(operationId = "agentAssets", summary = "素材库列表（来源、状态、授权范围筛选）")
    @GetMapping("/assets")
    @RequirePermission(Permissions.AGENT_ASSET)
    AgtAssetPage list(
            @RequestParam(required = false) String source,
            @RequestParam(required = false) String status,
            @RequestParam(required = false) String scope,
            @RequestParam(required = false) String productId,
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "20") int size) {
        PageResult<AssetView> r = assets.list(new AssetFilter(
                blank(source) ? null : source.trim(),
                blank(status) ? null : status.trim(),
                blank(scope) ? null : scope(scope),
                blank(productId) ? null : id(productId),
                page,
                size));
        return new AgtAssetPage(r.items().stream().map(AgtAssetResponse::of).toList(), r.total(), r.page(), r.size());
    }

    @Operation(operationId = "agentAsset", summary = "素材详情")
    @GetMapping("/assets/{assetId}")
    @RequirePermission(Permissions.AGENT_ASSET)
    AgtAssetResponse get(@PathVariable String assetId) {
        return AgtAssetResponse.of(assets.get(id(assetId)));
    }

    @Operation(operationId = "agentAssetUsages", summary = "素材被哪些帖子变体或上架引用")
    @GetMapping("/assets/{assetId}/usages")
    @RequirePermission(Permissions.AGENT_ASSET)
    List<AgtAssetUsage> usages(@PathVariable String assetId) {
        return assets.usagesOf(id(assetId)).stream().map(AgtAssetUsage::of).toList();
    }

    @Operation(operationId = "agentAssetSetLicense", summary = "改授权范围或撤销（涉及版权，写审计；返回不再被授权覆盖的引用）")
    @PutMapping("/assets/{assetId}/license")
    @RequirePermission(Permissions.AGENT_ASSET)
    AgtLicenseChangeResponse setLicense(
            @PathVariable String assetId,
            @RequestBody AgtSetLicenseRequest req,
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
            HttpServletRequest http) {
        SessionPrincipal p = Auth.admin(http);
        long id = id(assetId);
        Set<LicenseScope> scopes = EnumSet.noneOf(LicenseScope.class);
        if (req.licenseScopes() != null) {
            req.licenseScopes().forEach(s -> scopes.add(scope(s)));
        }
        return idempotency.run(
                "admin:" + p.accountId(),
                "agent.admin.asset.license",
                idempotencyKey,
                Map.of("assetId", assetId, "body", req),
                AgtLicenseChangeResponse.class,
                () -> {
                    AssetView before = assets.get(id);
                    LicenseChange c = assets.setLicense(new SetLicenseCommand(
                            id,
                            scopes,
                            req.licenseNote(),
                            req.licenseExpiresAt(),
                            req.revoked(),
                            req.version(),
                            p.accountId()));
                    Map<String, Object> detail = new LinkedHashMap<>();
                    detail.put(
                            "before",
                            before.licenseScopes().stream()
                                    .sorted()
                                    .map(Enum::name)
                                    .toList());
                    detail.put("beforeStatus", before.status());
                    detail.put(
                            "after",
                            c.asset().licenseScopes().stream()
                                    .sorted()
                                    .map(Enum::name)
                                    .toList());
                    detail.put("afterStatus", c.asset().status());
                    detail.put("affected", c.affected().size());
                    // 平台 SPI 计划 G2（platform-spi #709 约定）：不再被授权的帖子变体，未发布的帖子置回草稿、撤出发布队列
                    List<Long> variants = c.affected().stream()
                            .filter(u -> AssetApi.REF_POST_VARIANT.equals(u.refType()))
                            .map(u -> Long.parseLong(u.refId()))
                            .distinct()
                            .toList();
                    detail.put("postsReverted", posts.revertForUnlicensedAssets(variants, p.accountId()));
                    audit.record(new AuditApi.AuditRecordCommand(
                            null,
                            "ADMIN",
                            p.accountId(),
                            1L,
                            "agent:asset:license",
                            "AGT_ASSET",
                            assetId,
                            detail,
                            req.licenseNote(),
                            http.getRemoteAddr()));
                    return new AgtLicenseChangeResponse(
                            AgtAssetResponse.of(c.asset()),
                            c.affected().stream().map(AgtAssetUsage::of).toList());
                });
    }

    // ---------------------------------------------------------------- 内容红线检查

    @Operation(operationId = "agentContentCheck", summary = "内容红线检查（违禁词、功效宣称与内容红线；无副作用）")
    @PostMapping("/content-check")
    @RequirePermission(Permissions.AGENT_ASSET)
    AgtContentCheckResponse contentCheck(@RequestBody AgtContentCheckRequest req) {
        ContentCheckResult r = guard.check(new ContentCheckRequest(req.text(), null, List.of(), null));
        return new AgtContentCheckResponse(
                r.passed(),
                r.violations().stream()
                        .map(v -> new AgtViolation(
                                v.code(),
                                v.ruleCode(),
                                v.matched(),
                                v.start(),
                                v.end(),
                                v.messageKey(),
                                messages.text(v.messageKey(), List.of(), v.code(), ShopMessages.currentLocale())))
                        .toList(),
                r.redLinesApplied(),
                r.ruleVersion());
    }

    // ---------------------------------------------------------------- 工具

    private static LicenseScope scope(String s) {
        try {
            return LicenseScope.valueOf(s.trim());
        } catch (IllegalArgumentException | NullPointerException e) {
            throw new BizException(AgentError.AGT_ASSET_INVALID);
        }
    }

    private static boolean blank(String s) {
        return s == null || s.isBlank();
    }

    private static long id(String s) {
        try {
            return Long.parseLong(s == null ? "" : s.trim());
        } catch (NumberFormatException e) {
            throw new BizException(AgentError.AGT_ASSET_NOT_FOUND);
        }
    }
}
