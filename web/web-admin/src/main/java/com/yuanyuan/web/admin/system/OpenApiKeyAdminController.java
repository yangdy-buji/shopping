package com.yuanyuan.web.admin.system;

import com.yuanyuan.common.BizException;
import com.yuanyuan.common.CommonError;
import com.yuanyuan.common.web.auth.Auth;
import com.yuanyuan.common.web.auth.RequirePermission;
import com.yuanyuan.common.web.auth.SessionPrincipal;
import com.yuanyuan.user.api.OpenApiKeyApi;
import com.yuanyuan.user.api.Permissions;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Set;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/**
 * 系统设置 / 发品协议 API Key（权限 open:manage；API 与鉴权规范 §9）：按调用方签发、轮换与吊销。明文只在创建与轮换的响应中出现一次。
 * 一期员工的商家视角固定为自营卖家。
 */
@Tag(name = "admin-open-api-key")
@RestController
@RequestMapping("/api/admin/v1/system/open-api-keys")
class OpenApiKeyAdminController {

    private final OpenApiKeyApi keys;

    OpenApiKeyAdminController(OpenApiKeyApi keys) {
        this.keys = keys;
    }

    record CreateKeyRequest(@NotBlank String name, Set<String> scopes, Instant expiresAt) {}

    record RotateKeyRequest(Integer overlapHours) {}

    record CreatedKeyResponse(String keyId, String prefix, String plaintextKey) {}

    record ApiKeyItem(
            String keyId,
            String name,
            String prefix,
            Set<String> scopes,
            String status,
            Instant lastUsedAt,
            Instant expiresAt,
            Instant createdAt,
            String createdBy,
            boolean idle) {}

    @Operation(summary = "API Key 列表")
    @RequirePermission(Permissions.OPEN_MANAGE)
    @GetMapping
    List<ApiKeyItem> list(HttpServletRequest http) {
        return keys.list(seller(Auth.admin(http))).stream()
                .map(k -> new ApiKeyItem(
                        String.valueOf(k.keyId()),
                        k.name(),
                        k.prefix(),
                        k.scopes(),
                        k.status(),
                        k.lastUsedAt(),
                        k.expiresAt(),
                        k.createdAt(),
                        String.valueOf(k.createdBy()),
                        k.idle()))
                .toList();
    }

    @Operation(summary = "签发 API Key（明文只返回这一次）")
    @RequirePermission(Permissions.OPEN_MANAGE)
    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    CreatedKeyResponse create(@Valid @RequestBody CreateKeyRequest req, HttpServletRequest http) {
        SessionPrincipal p = Auth.admin(http);
        OpenApiKeyApi.CreatedApiKey k = keys.create(
                seller(p), p.accountId(), req.name(), req.scopes() == null ? Set.of() : req.scopes(), req.expiresAt());
        return new CreatedKeyResponse(String.valueOf(k.keyId()), k.prefix(), k.plaintextKey());
    }

    @Operation(summary = "吊销（立即失效）")
    @RequirePermission(Permissions.OPEN_MANAGE)
    @PostMapping("/{keyId}/revoke")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void revoke(@PathVariable String keyId, HttpServletRequest http) {
        SessionPrincipal p = Auth.admin(http);
        keys.revoke(seller(p), p.accountId(), parse(keyId));
    }

    @Operation(summary = "轮换：签发新 Key，旧 Key 在重叠期后过期（默认 24 小时，0 为立即吊销）")
    @RequirePermission(Permissions.OPEN_MANAGE)
    @PostMapping("/{keyId}/rotate")
    CreatedKeyResponse rotate(
            @PathVariable String keyId, @RequestBody(required = false) RotateKeyRequest req, HttpServletRequest http) {
        SessionPrincipal p = Auth.admin(http);
        int hours = req == null || req.overlapHours() == null ? 24 : Math.max(0, Math.min(req.overlapHours(), 24 * 30));
        OpenApiKeyApi.CreatedApiKey k = keys.rotate(seller(p), p.accountId(), parse(keyId), Duration.ofHours(hours));
        return new CreatedKeyResponse(String.valueOf(k.keyId()), k.prefix(), k.plaintextKey());
    }

    private static long seller(SessionPrincipal p) {
        return p.sellerId() == null ? 1L : p.sellerId();
    }

    private static long parse(String id) {
        try {
            return Long.parseLong(id);
        } catch (NumberFormatException e) {
            throw new BizException(CommonError.COMMON_NOT_FOUND);
        }
    }
}
