package com.yuanyuan.agent.domain;

import com.yuanyuan.agent.api.LicenseScope;
import java.time.Instant;
import java.util.Optional;
import java.util.Set;

/** 素材能否用于某用途（平台 SPI 计划 G1）：纯函数，{@code AssetService.usable} 与引用登记共用一套判定。 */
public final class AssetLicense {

    private AssetLicense() {}

    public static final String ACTIVE = "ACTIVE";
    public static final String REVOKED = "REVOKED";

    public static final String NOT_FOUND = "NOT_FOUND";
    public static final String NOT_LICENSED = "NOT_LICENSED";
    public static final String EXPIRED = "EXPIRED";
    public static final String LIBRARY_DISABLED = "LIBRARY_DISABLED";

    /** 资源 key 前缀：{@code AGT_ASSET_UNUSABLE.<原因>}。 */
    public static final String MESSAGE_PREFIX = "AGT_ASSET_UNUSABLE.";

    /** 不可用的原因；可用为空。顺序：已撤销 → 已过期 → 授权范围不含该用途。 */
    public static Optional<String> unusableReason(
            String status, Set<LicenseScope> scopes, Instant expiresAt, Instant now, LicenseScope usage) {
        if (REVOKED.equals(status)) {
            return Optional.of(REVOKED);
        }
        if (expiresAt != null && !now.isBefore(expiresAt)) {
            return Optional.of(EXPIRED);
        }
        if (scopes == null || !scopes.contains(usage)) {
            return Optional.of(NOT_LICENSED);
        }
        return Optional.empty();
    }

    public static String messageKey(String reason) {
        return MESSAGE_PREFIX + reason;
    }
}
