package com.yuanyuan.user.application;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper;
import com.yuanyuan.common.BizException;
import com.yuanyuan.common.crypto.Hashes;
import com.yuanyuan.notification.api.NotificationSendApi;
import com.yuanyuan.user.api.AuthApi.LoginRecord;
import com.yuanyuan.user.api.AuthApi.RecordLoginCommand;
import com.yuanyuan.user.api.AuthApi.SessionView;
import com.yuanyuan.user.api.UserError;
import com.yuanyuan.user.domain.DeviceLabels;
import com.yuanyuan.user.infrastructure.AuthSessionMapper;
import com.yuanyuan.user.infrastructure.AuthSessionRow;
import com.yuanyuan.user.infrastructure.SessionStore;
import com.yuanyuan.user.infrastructure.UserMapper;
import com.yuanyuan.user.infrastructure.UserRow;
import java.time.Clock;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * 设备登录记录（auth_session）：会话列表只显示 Redis 中仍有效的会话；远程登出与“不是我”链接同时删除 Redis 会话。
 * 买家在新设备上登录（该账号以前登录过、但没有这个设备 Cookie 的记录）发提醒邮件；没有邮箱的发站内信。
 */
@Component
class LoginSessions {

    private final AuthSessionMapper sessions;
    private final SessionStore store;
    private final UserMapper users;
    private final NotificationSendApi notifications;
    private final Clock clock;
    private final String buyerBaseUrl;

    LoginSessions(
            AuthSessionMapper sessions,
            SessionStore store,
            UserMapper users,
            NotificationSendApi notifications,
            Clock clock,
            @Value("${shop.buyer.base-url:http://localhost:8000}") String buyerBaseUrl) {
        this.sessions = sessions;
        this.store = store;
        this.users = users;
        this.notifications = notifications;
        this.clock = clock;
        this.buyerBaseUrl = buyerBaseUrl;
    }

    LoginRecord record(RecordLoginCommand cmd) {
        LocalDateTime now = now();
        boolean knownDevice = cmd.deviceId() != null
                && sessions.selectCount(new QueryWrapper<AuthSessionRow>()
                                .eq("account_type", cmd.accountType())
                                .eq("account_id", cmd.accountId())
                                .eq("device_id", cmd.deviceId()))
                        > 0;
        boolean hasHistory = sessions.selectCount(new QueryWrapper<AuthSessionRow>()
                        .eq("account_type", cmd.accountType())
                        .eq("account_id", cmd.accountId()))
                > 0;
        String revokeToken = Hashes.randomToken();
        AuthSessionRow row = new AuthSessionRow();
        row.accountType = cmd.accountType();
        row.accountId = cmd.accountId();
        row.sessionIdHash = Hashes.sha256Hex(cmd.sessionId());
        row.revokeTokenHash = Hashes.sha256Hex(revokeToken);
        row.deviceId = cmd.deviceId();
        row.deviceLabel = DeviceLabels.from(cmd.userAgent());
        row.ipRegion = DeviceLabels.ipRegion(cmd.ip());
        row.lastSeenAt = now;
        row.expiresAt = LocalDateTime.ofInstant(cmd.absoluteExpiresAt(), ZoneOffset.UTC);
        row.createdAt = now;
        sessions.insert(row);

        boolean newDevice = !cmd.firstLogin() && hasHistory && !knownDevice;
        if (newDevice && "BUYER".equals(cmd.accountType())) {
            UserRow u = users.selectById(cmd.accountId());
            if (u != null && u.email != null) {
                notifications.sendNow(new NotificationSendApi.SendNowCommand(
                        "new-device-" + row.id,
                        "AUTH_NEW_DEVICE",
                        "EMAIL",
                        "BUYER",
                        u.id,
                        u.email,
                        Map.of(
                                "device",
                                row.deviceLabel,
                                "revokeUrl",
                                buyerBaseUrl + "/account/sessions/revoke?token=" + revokeToken)));
            } else if (u != null) {
                // 只有手机号的账号（中国站）没有邮箱：发站内信，点开到账户页的“已登录设备”自行登出（cn-#97）
                notifications.sendNow(new NotificationSendApi.SendNowCommand(
                        "INBOX:new-device-" + row.id,
                        "AUTH_NEW_DEVICE",
                        "INBOX",
                        "BUYER",
                        u.id,
                        null,
                        Map.of("device", row.deviceLabel, "link", "/account")));
            }
        }
        return new LoginRecord(row.id, newDevice);
    }

    List<SessionView> list(String accountType, long accountId, String currentSessionId) {
        Set<String> liveHashes = store.liveSessionIds(accountType + ":" + accountId).stream()
                .map(Hashes::sha256Hex)
                .collect(Collectors.toSet());
        String currentHash = currentSessionId == null ? null : Hashes.sha256Hex(currentSessionId);
        LocalDateTime now = now();
        return sessions
                .selectList(new QueryWrapper<AuthSessionRow>()
                        .eq("account_type", accountType)
                        .eq("account_id", accountId)
                        .isNull("revoked_at")
                        .gt("expires_at", now))
                .stream()
                .filter(r -> liveHashes.contains(r.sessionIdHash) || r.sessionIdHash.equals(currentHash))
                .sorted(Comparator.comparing((AuthSessionRow r) -> r.createdAt).reversed())
                .map(r -> new SessionView(
                        r.id,
                        r.deviceLabel,
                        r.ipRegion,
                        r.createdAt.toInstant(ZoneOffset.UTC),
                        r.sessionIdHash.equals(currentHash)))
                .toList();
    }

    void revoke(String accountType, long accountId, long authSessionId) {
        AuthSessionRow r = sessions.selectById(authSessionId);
        if (r == null || !r.accountType.equals(accountType) || r.accountId != accountId) {
            throw new BizException(UserError.AUTH_SESSION_NOT_FOUND);
        }
        terminate(r);
    }

    boolean revokeByToken(String token) {
        if (token == null || token.isBlank()) {
            return false;
        }
        AuthSessionRow r =
                sessions.selectOne(new QueryWrapper<AuthSessionRow>().eq("revoke_token_hash", Hashes.sha256Hex(token)));
        if (r == null || r.revokedAt != null) {
            return false;
        }
        terminate(r);
        return true;
    }

    void revokeAll(String accountType, long accountId) {
        store.deleteAll(accountType + ":" + accountId);
        // 一条语句标记全部未吊销的设备记录（原先逐行 select + updateById）
        sessions.update(
                null,
                new UpdateWrapper<AuthSessionRow>()
                        .eq("account_type", accountType)
                        .eq("account_id", accountId)
                        .isNull("revoked_at")
                        .set("revoked_at", now()));
    }

    /** 除当前设备记录外全部登出（改邮箱完成后轮换会话：其他设备下线，当前会话由接口层换新 id；变更 iteration-4 #315）。 */
    void revokeOthers(String accountType, long accountId, long keepAuthSessionId) {
        List<AuthSessionRow> live = sessions.selectList(new QueryWrapper<AuthSessionRow>()
                .eq("account_type", accountType)
                .eq("account_id", accountId)
                .isNull("revoked_at")
                .ne("id", keepAuthSessionId));
        for (AuthSessionRow r : live) {
            terminate(r);
        }
    }

    private void terminate(AuthSessionRow r) {
        for (String id : store.liveSessionIds(r.accountType + ":" + r.accountId)) {
            if (Hashes.sha256Hex(id).equals(r.sessionIdHash)) {
                store.delete(id);
            }
        }
        sessions.update(
                null,
                new UpdateWrapper<AuthSessionRow>()
                        .eq("id", r.id)
                        .isNull("revoked_at")
                        .set("revoked_at", now()));
    }

    private LocalDateTime now() {
        return LocalDateTime.ofInstant(clock.instant(), ZoneOffset.UTC);
    }
}
