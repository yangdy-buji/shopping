package com.yuanyuan.web.admin.growth;

import com.yuanyuan.common.BizException;
import com.yuanyuan.common.web.auth.Auth;
import com.yuanyuan.common.web.auth.RequirePermission;
import com.yuanyuan.common.web.auth.SessionPrincipal;
import com.yuanyuan.growth.api.GrowthAccountApi;
import com.yuanyuan.growth.api.GrowthAccountApi.AccountView;
import com.yuanyuan.growth.api.GrowthError;
import com.yuanyuan.growth.api.Platform;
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
 * 社媒账号（平台 SPI 计划 G2；页面「营销与导购 → 社媒账号」）。查看 growth:read，增改停 growth:account（敏感，写审计）；授权与令牌在 G3。
 */
@Tag(name = "admin-growth-account")
@RestController
@RequestMapping("/api/admin/v1/growth/accounts")
class GrowthAccountAdminController {

    private final GrowthAccountApi accounts;
    private final AuditApi audit;
    private final AdminIdempotency idempotency;

    GrowthAccountAdminController(GrowthAccountApi accounts, AuditApi audit, AdminIdempotency idempotency) {
        this.accounts = accounts;
        this.audit = audit;
        this.idempotency = idempotency;
    }

    record GrwAccount(
            String accountId,
            String platform,
            String handle,
            String displayName,
            String providerCode,
            int dailyCap,
            String status,
            Instant warmupUntil,
            boolean warmingUp,
            Instant tokenExpiresAt,
            int version,
            Instant createdAt,
            Instant updatedAt) {
        static GrwAccount of(AccountView a) {
            return new GrwAccount(
                    String.valueOf(a.accountId()),
                    a.platform().name(),
                    a.handle(),
                    a.displayName(),
                    a.providerCode(),
                    a.dailyCap(),
                    a.status(),
                    a.warmupUntil(),
                    a.warmingUp(),
                    a.tokenExpiresAt(),
                    a.version(),
                    a.createdAt(),
                    a.updatedAt());
        }
    }

    /** @param version 修改时必填（新建忽略） */
    record GrwSaveAccountRequest(
            String platform,
            String handle,
            String displayName,
            Integer dailyCap,
            String status,
            Instant warmupUntil,
            Integer version) {}

    @Operation(operationId = "growthAccounts", summary = "社媒账号列表")
    @GetMapping
    @RequirePermission(Permissions.GROWTH_READ)
    List<GrwAccount> list() {
        return accounts.list().stream().map(GrwAccount::of).toList();
    }

    @Operation(operationId = "growthCreateAccount", summary = "添加社媒账号（新账号预热期内只人工发）")
    @PostMapping
    @RequirePermission(Permissions.GROWTH_ACCOUNT)
    GrwAccount create(
            @RequestBody GrwSaveAccountRequest req,
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
            HttpServletRequest http) {
        SessionPrincipal p = Auth.admin(http);
        return idempotency.run(
                "admin:" + p.accountId(), "growth.admin.account.create", idempotencyKey, req, GrwAccount.class, () -> {
                    AccountView a = accounts.create(command(req, p));
                    audit(p, http, "growth:account:create", a);
                    return GrwAccount.of(a);
                });
    }

    @Operation(operationId = "growthUpdateAccount", summary = "修改社媒账号（账号名、每日上限、启停、预热截止）")
    @PutMapping("/{accountId}")
    @RequirePermission(Permissions.GROWTH_ACCOUNT)
    GrwAccount update(
            @PathVariable String accountId,
            @RequestBody GrwSaveAccountRequest req,
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
            HttpServletRequest http) {
        SessionPrincipal p = Auth.admin(http);
        if (req.version() == null) {
            throw new BizException(GrowthError.GRW_INVALID);
        }
        return idempotency.run(
                "admin:" + p.accountId(),
                "growth.admin.account.update",
                idempotencyKey,
                Map.of("accountId", accountId, "body", req),
                GrwAccount.class,
                () -> {
                    AccountView a = accounts.update(PostAdminController.id(accountId), req.version(), command(req, p));
                    audit(p, http, "growth:account:update", a);
                    return GrwAccount.of(a);
                });
    }

    private static GrowthAccountApi.SaveAccountCommand command(GrwSaveAccountRequest req, SessionPrincipal p) {
        return new GrowthAccountApi.SaveAccountCommand(
                Platform.parse(req.platform()),
                req.handle(),
                req.displayName(),
                req.dailyCap(),
                req.status(),
                req.warmupUntil(),
                p.accountId());
    }

    private void audit(SessionPrincipal p, HttpServletRequest http, String action, AccountView a) {
        Map<String, Object> detail = new LinkedHashMap<>();
        detail.put("platform", a.platform().name());
        detail.put("status", a.status());
        detail.put("dailyCap", a.dailyCap());
        detail.put(
                "warmupUntil", a.warmupUntil() == null ? null : a.warmupUntil().toString());
        audit.record(new AuditApi.AuditRecordCommand(
                null,
                "ADMIN",
                p.accountId(),
                1L,
                action,
                "GRW_ACCOUNT",
                String.valueOf(a.accountId()),
                detail,
                null,
                http.getRemoteAddr()));
    }
}
