package com.yuanyuan.user.api;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.Set;

/**
 * 开放平台鉴权（open-auth，一期：商家 API Key；设计“用户、商家与权限 / 开放平台应用与授权”、API 与鉴权规范 §9）。
 * 明文只在创建或轮换时返回一次；库里只存前缀与 HMAC-SHA256 哈希。创建、吊销、轮换记审计（operation_log）。
 */
public interface OpenApiKeyApi {

    /** 已登记的 scope（随对应开放接口上线时增加）；label:print 只给仓库的面单打印助手（cn-#165）。 */
    Set<String> SCOPES = Set.of("listing:read", "listing:write", "listing:publish", "label:print");

    /**
     * @param scopes 至少一个，取值见 {@link #SCOPES}
     * @param expiresAt 为空表示不过期（未使用提醒见 OpenApiKeyHousekeeping：默认 90 天，sys_config open.api-key.idle-reminder-days）
     */
    CreatedApiKey create(long sellerId, long staffId, String name, Set<String> scopes, Instant expiresAt);

    /** 立即吊销（幂等：已吊销的再吊销无副作用）。 */
    void revoke(long sellerId, long staffId, long keyId);

    /**
     * 轮换：签发同名同 scope 的新 Key；旧 Key 在 overlap 后过期（新旧并存一段时间，overlap 为 0 则立即吊销旧 Key）。
     */
    CreatedApiKey rotate(long sellerId, long staffId, long keyId, Duration overlap);

    List<ApiKeyView> list(long sellerId);

    /**
     * web-open 调用：按前缀查记录、常量时间比对哈希、校验状态与过期（过期的置 EXPIRED），更新 last_used_at（每分钟最多写一次）。
     * 无效时返回空，不区分原因（防探测）。
     */
    Optional<ApiKeyPrincipal> authenticate(String presentedKey);

    record CreatedApiKey(long keyId, String plaintextKey, String prefix) {}

    /**
     * @param status ACTIVE / REVOKED / EXPIRED（已过期但未被访问过的 Key 读时判定为 EXPIRED）
     * @param idle 有效且连续未使用达到提醒天数（与提醒任务同一判定）
     */
    record ApiKeyView(
            long keyId,
            String name,
            String prefix,
            Set<String> scopes,
            String status,
            Instant lastUsedAt,
            Instant expiresAt,
            Instant createdAt,
            long createdBy,
            boolean idle) {}

    record ApiKeyPrincipal(long sellerId, long keyId, String prefix, Set<String> scopes) {}
}
