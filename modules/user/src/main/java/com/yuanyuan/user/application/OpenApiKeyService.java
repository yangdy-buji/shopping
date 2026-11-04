package com.yuanyuan.user.application;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper;
import com.yuanyuan.common.BizException;
import com.yuanyuan.common.config.SysConfig;
import com.yuanyuan.common.crypto.Hashes;
import com.yuanyuan.common.crypto.SecurityKeys;
import com.yuanyuan.user.api.AuditApi;
import com.yuanyuan.user.api.OpenApiKeyApi;
import com.yuanyuan.user.api.UserError;
import com.yuanyuan.user.domain.ApiKeyStatus;
import com.yuanyuan.user.domain.ApiKeys;
import com.yuanyuan.user.infrastructure.OpenApiKeyMapper;
import com.yuanyuan.user.infrastructure.OpenApiKeyRow;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

/** 商家 API Key（open-auth 一期）。 */
@Service
class OpenApiKeyService implements OpenApiKeyApi {

    private static final Duration LAST_USED_GRANULARITY = Duration.ofMinutes(1);

    private final OpenApiKeyMapper keys;
    private final SecurityKeys securityKeys;
    private final AuditApi audit;
    private final JsonMapper json;
    private final SysConfig config;
    private final Clock clock;

    OpenApiKeyService(
            OpenApiKeyMapper keys,
            SecurityKeys securityKeys,
            AuditApi audit,
            JsonMapper json,
            SysConfig config,
            Clock clock) {
        this.config = config;
        this.keys = keys;
        this.securityKeys = securityKeys;
        this.audit = audit;
        this.json = json;
        this.clock = clock;
    }

    @Override
    @Transactional
    public CreatedApiKey create(long sellerId, long staffId, String name, Set<String> scopes, Instant expiresAt) {
        if (name == null
                || name.isBlank()
                || name.length() > 128
                || scopes == null
                || scopes.isEmpty()
                || !SCOPES.containsAll(scopes)
                || (expiresAt != null && !expiresAt.isAfter(clock.instant()))) {
            throw new BizException(UserError.USER_API_KEY_INVALID);
        }
        CreatedApiKey created = insert(sellerId, staffId, name.trim(), scopes, expiresAt, null);
        audit(
                staffId,
                sellerId,
                "open:key:create",
                created.keyId(),
                Map.of("prefix", created.prefix(), "scopes", new TreeSet<>(scopes)));
        return created;
    }

    private CreatedApiKey insert(
            long sellerId, long staffId, String name, Set<String> scopes, Instant expiresAt, Long rotatedFrom) {
        ApiKeys.Generated g = ApiKeys.generate();
        LocalDateTime now = now();
        OpenApiKeyRow r = new OpenApiKeyRow();
        r.sellerId = sellerId;
        r.name = name;
        r.keyPrefix = g.prefix();
        r.keyHash = ApiKeys.hash(securityKeys.hmacKey(), g.plaintext());
        r.scopes = json.writeValueAsString(new TreeSet<>(scopes));
        r.status = ApiKeyStatus.ACTIVE.name();
        r.expiresAt = expiresAt == null ? null : LocalDateTime.ofInstant(expiresAt, ZoneOffset.UTC);
        r.createdBy = staffId;
        r.rotatedFrom = rotatedFrom;
        r.version = 0;
        r.createdAt = now;
        r.updatedAt = now;
        keys.insert(r);
        return new CreatedApiKey(r.id, g.plaintext(), g.prefix());
    }

    @Override
    @Transactional
    public void revoke(long sellerId, long staffId, long keyId) {
        OpenApiKeyRow r = owned(sellerId, keyId);
        if (ApiKeyStatus.REVOKED.is(r.status)) {
            return;
        }
        keys.update(
                null,
                new UpdateWrapper<OpenApiKeyRow>()
                        .set("status", ApiKeyStatus.REVOKED.name())
                        .set("revoked_by", staffId)
                        .set("version", r.version + 1)
                        .set("updated_at", now())
                        .eq("id", r.id)
                        .eq("version", r.version));
        audit(staffId, sellerId, "open:key:revoke", keyId, Map.of("prefix", r.keyPrefix));
    }

    @Override
    @Transactional
    public CreatedApiKey rotate(long sellerId, long staffId, long keyId, Duration overlap) {
        OpenApiKeyRow old = owned(sellerId, keyId);
        if (!ApiKeyStatus.ACTIVE.is(effectiveStatus(old))) {
            throw new BizException(UserError.USER_API_KEY_NOT_ACTIVE);
        }
        Duration o = overlap == null || overlap.isNegative() ? Duration.ZERO : overlap;
        CreatedApiKey created = insert(
                sellerId,
                staffId,
                old.name,
                scopes(old),
                old.expiresAt == null ? null : old.expiresAt.toInstant(ZoneOffset.UTC),
                old.id);
        UpdateWrapper<OpenApiKeyRow> u = new UpdateWrapper<OpenApiKeyRow>()
                .set("version", old.version + 1)
                .set("updated_at", now())
                .eq("id", old.id)
                .eq("version", old.version);
        if (o.isZero()) {
            u.set("status", ApiKeyStatus.REVOKED.name()).set("revoked_by", staffId);
        } else {
            LocalDateTime until = now().plus(o);
            if (old.expiresAt == null || old.expiresAt.isAfter(until)) {
                u.set("expires_at", until);
            }
        }
        keys.update(null, u);
        Map<String, Object> detail = new LinkedHashMap<>();
        detail.put("oldPrefix", old.keyPrefix);
        detail.put("newPrefix", created.prefix());
        detail.put("overlapSeconds", o.toSeconds());
        audit(staffId, sellerId, "open:key:rotate", keyId, detail);
        return created;
    }

    @Override
    public List<ApiKeyView> list(long sellerId) {
        int idleDays = config.getInt(OpenApiKeyHousekeeping.IDLE_DAYS_KEY, ApiKeys.DEFAULT_IDLE_REMINDER_DAYS);
        Instant now = clock.instant();
        return keys
                .selectList(new QueryWrapper<OpenApiKeyRow>()
                        .eq("seller_id", sellerId)
                        .orderByDesc("id"))
                .stream()
                .map(r -> new ApiKeyView(
                        r.id,
                        r.name,
                        r.keyPrefix,
                        scopes(r),
                        effectiveStatus(r),
                        instant(r.lastUsedAt),
                        instant(r.expiresAt),
                        instant(r.createdAt),
                        r.createdBy,
                        ApiKeyStatus.ACTIVE.is(effectiveStatus(r))
                                && ApiKeys.idle(instant(r.lastUsedAt), instant(r.createdAt), now, idleDays)))
                .toList();
    }

    @Override
    public Optional<ApiKeyPrincipal> authenticate(String presentedKey) {
        Optional<String> prefix = ApiKeys.prefixOf(presentedKey);
        if (prefix.isEmpty()) {
            return Optional.empty();
        }
        OpenApiKeyRow r = keys.selectOne(new QueryWrapper<OpenApiKeyRow>().eq("key_prefix", prefix.get()));
        if (r == null || !Hashes.constantTimeEquals(r.keyHash, ApiKeys.hash(securityKeys.hmacKey(), presentedKey))) {
            return Optional.empty();
        }
        LocalDateTime now = now();
        if (!ApiKeyStatus.ACTIVE.is(r.status)) {
            return Optional.empty();
        }
        if (r.expiresAt != null && !r.expiresAt.isAfter(now)) {
            keys.update(
                    null,
                    new UpdateWrapper<OpenApiKeyRow>()
                            .set("status", ApiKeyStatus.EXPIRED.name())
                            .set("updated_at", now)
                            .eq("id", r.id)
                            .eq("status", ApiKeyStatus.ACTIVE.name()));
            return Optional.empty();
        }
        if (r.lastUsedAt == null || r.lastUsedAt.plus(LAST_USED_GRANULARITY).isBefore(now)) {
            keys.update(
                    null,
                    new UpdateWrapper<OpenApiKeyRow>().set("last_used_at", now).eq("id", r.id));
        }
        return Optional.of(new ApiKeyPrincipal(r.sellerId, r.id, r.keyPrefix, scopes(r)));
    }

    private OpenApiKeyRow owned(long sellerId, long keyId) {
        OpenApiKeyRow r = keys.selectById(keyId);
        if (r == null || r.sellerId != sellerId) {
            throw new BizException(UserError.USER_API_KEY_NOT_FOUND);
        }
        return r;
    }

    private String effectiveStatus(OpenApiKeyRow r) {
        if (ApiKeyStatus.ACTIVE.is(r.status) && r.expiresAt != null && !r.expiresAt.isAfter(now())) {
            return ApiKeyStatus.EXPIRED.name();
        }
        return r.status;
    }

    private Set<String> scopes(OpenApiKeyRow r) {
        return Set.copyOf(json.readValue(r.scopes, new TypeReference<List<String>>() {}));
    }

    private void audit(long staffId, long sellerId, String action, long keyId, Map<String, Object> detail) {
        audit.record(new AuditApi.AuditRecordCommand(
                null, "ADMIN", staffId, sellerId, action, "OPEN_API_KEY", String.valueOf(keyId), detail, null, null));
    }

    private LocalDateTime now() {
        return LocalDateTime.ofInstant(clock.instant(), ZoneOffset.UTC);
    }

    private static Instant instant(LocalDateTime t) {
        return t == null ? null : t.toInstant(ZoneOffset.UTC);
    }
}
