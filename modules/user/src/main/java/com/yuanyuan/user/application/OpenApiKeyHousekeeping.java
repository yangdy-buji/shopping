package com.yuanyuan.user.application;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper;
import com.yuanyuan.common.config.SysConfig;
import com.yuanyuan.notification.api.NotificationSendApi;
import com.yuanyuan.user.domain.AdminStatus;
import com.yuanyuan.user.domain.ApiKeyStatus;
import com.yuanyuan.user.domain.ApiKeys;
import com.yuanyuan.user.infrastructure.AdminAccountMapper;
import com.yuanyuan.user.infrastructure.AdminAccountRow;
import com.yuanyuan.user.infrastructure.OpenApiKeyMapper;
import com.yuanyuan.user.infrastructure.OpenApiKeyRow;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * API Key 到期与未使用提醒（“超时与定时任务”开放平台 API Key 到期：到期置 EXPIRED；90 天未使用提醒；切片 U4，变更 iteration-5 #276）。
 *
 * <p>提醒发给 Key 的创建人（停用或已删除时退到运营邮箱），每个闲置期一次：提醒后 Key 再被使用，下一个闲置期再提醒一次。只提醒，不自动吊销。
 * 先发后记：发送按 requestId（Key + 闲置起点）幂等，崩溃重跑不重复；没有收件人时不记，下次再试。日志只记 keyId 与前缀。
 */
@Component
class OpenApiKeyHousekeeping {

    private static final Logger log = LoggerFactory.getLogger(OpenApiKeyHousekeeping.class);

    static final String IDLE_DAYS_KEY = "open.api-key.idle-reminder-days";
    static final String TEMPLATE = "OPEN_API_KEY_UNUSED";
    static final String MAPPING_EVENT = "OpenApiKeyIdle";
    private static final int BATCH = 200;
    private static final DateTimeFormatter TIME =
            DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm").withZone(ZoneOffset.UTC);

    private final OpenApiKeyMapper keys;
    private final AdminAccountMapper accounts;
    private final NotificationSendApi notifications;
    private final SysConfig config;
    private final Clock clock;
    private final String opsEmail;
    private final String adminBaseUrl;

    OpenApiKeyHousekeeping(
            OpenApiKeyMapper keys,
            AdminAccountMapper accounts,
            NotificationSendApi notifications,
            SysConfig config,
            Clock clock,
            @Value("${shop.notification.ops-email:}") String opsEmail,
            @Value("${shop.admin.base-url:http://localhost:8001}") String adminBaseUrl) {
        this.keys = keys;
        this.accounts = accounts;
        this.notifications = notifications;
        this.config = config;
        this.clock = clock;
        this.opsEmail = opsEmail;
        this.adminBaseUrl = adminBaseUrl;
    }

    /** 到期的 ACTIVE 置 EXPIRED（鉴权时仍读时判定）。 */
    int expireDue() {
        LocalDateTime now = now();
        return keys.update(
                null,
                new UpdateWrapper<OpenApiKeyRow>()
                        .set("status", ApiKeyStatus.EXPIRED.name())
                        .set("updated_at", now)
                        .eq("status", ApiKeyStatus.ACTIVE.name())
                        .isNotNull("expires_at")
                        .le("expires_at", now));
    }

    /** @return 本次发出的提醒数 */
    int remindIdle() {
        // 不是法定通知（#260 的清单之外）：运营在映射页停用后不发，也不记 unused_reminded_at（重新启用后照常提醒，变更 iteration-5 #337）
        if (!notifications.emailMappingEnabled(MAPPING_EVENT, "OPS", TEMPLATE)) {
            return 0;
        }
        int idleDays = config.getInt(IDLE_DAYS_KEY, ApiKeys.DEFAULT_IDLE_REMINDER_DAYS);
        Instant nowInstant = clock.instant();
        LocalDateTime cutoff = LocalDateTime.ofInstant(nowInstant.minus(Duration.ofDays(idleDays)), ZoneOffset.UTC);
        List<OpenApiKeyRow> idle = keys.selectList(new QueryWrapper<OpenApiKeyRow>()
                .eq("status", ApiKeyStatus.ACTIVE.name())
                .apply("COALESCE(last_used_at, created_at) <= {0}", cutoff)
                .and(w -> w.isNull("unused_reminded_at").or().apply("last_used_at > unused_reminded_at"))
                .orderByAsc("id")
                .last("LIMIT " + BATCH));
        int sent = 0;
        for (OpenApiKeyRow k : idle) {
            String to = recipient(k);
            if (to == null) {
                log.warn("api key idle reminder skipped, no recipient: keyId={} prefix={}", k.id, k.keyPrefix);
                continue;
            }
            notifications.sendNow(new NotificationSendApi.SendNowCommand(
                    requestId(k), TEMPLATE, "EMAIL", "ADMIN", k.createdBy, to, vars(k, idleDays)));
            keys.update(
                    null,
                    new UpdateWrapper<OpenApiKeyRow>()
                            .set("unused_reminded_at", now())
                            .eq("id", k.id));
            sent++;
        }
        return sent;
    }

    private String recipient(OpenApiKeyRow k) {
        AdminAccountRow creator = accounts.selectById(k.createdBy);
        if (creator != null && AdminStatus.ACTIVE.name().equals(creator.status) && creator.loginEmail != null) {
            return creator.loginEmail;
        }
        return opsEmail == null || opsEmail.isBlank() ? null : opsEmail;
    }

    /** 闲置起点不变，同一轮提醒不重复。 */
    static String requestId(OpenApiKeyRow k) {
        LocalDateTime since = k.lastUsedAt != null ? k.lastUsedAt : k.createdAt;
        return TEMPLATE + ":" + k.id + ":" + since.toEpochSecond(ZoneOffset.UTC);
    }

    private Map<String, String> vars(OpenApiKeyRow k, int idleDays) {
        Map<String, String> v = new LinkedHashMap<>();
        v.put("keyName", k.name);
        v.put("keyPrefix", k.keyPrefix);
        v.put("idleDays", String.valueOf(idleDays));
        v.put("lastUsed", k.lastUsedAt == null ? "never" : TIME.format(k.lastUsedAt.toInstant(ZoneOffset.UTC)));
        v.put("adminUrl", adminBaseUrl + "/system/open-api-keys");
        return v;
    }

    private LocalDateTime now() {
        return LocalDateTime.ofInstant(clock.instant(), ZoneOffset.UTC);
    }
}
