package com.yuanyuan.user.application;

import com.yuanyuan.user.api.StaffSessionRevoker;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;

/** {@link StaffSessionRevoker} 的实现：标记写 Redis，会话由 {@link LoginSessions#revokeAll} 删除。 */
@Service
class StaffSessionRevocations implements StaffSessionRevoker {

    static final String PREFIX = "admin-staff-revoked:";
    static final Duration TTL = Duration.ofHours(13);
    static final String ADMIN = "ADMIN";

    private final StringRedisTemplate redis;
    private final LoginSessions sessions;
    private final Clock clock;

    StaffSessionRevocations(StringRedisTemplate redis, LoginSessions sessions, Clock clock) {
        this.redis = redis;
        this.sessions = sessions;
        this.clock = clock;
    }

    @Override
    public void revoke(long accountId) {
        // 先写标记：并发的登录回调若在删会话之后才记下会话，凭标记作废它
        redis.opsForValue().set(PREFIX + accountId, String.valueOf(clock.millis()), TTL);
        sessions.revokeAll(ADMIN, accountId);
    }

    @Override
    public boolean revokedSince(long accountId, Instant since) {
        String v = redis.opsForValue().get(PREFIX + accountId);
        if (v == null) {
            return false;
        }
        try {
            return Long.parseLong(v) >= since.toEpochMilli();
        } catch (NumberFormatException e) {
            // 格式不对的标记按已删会话处理（偏安全）
            return true;
        }
    }
}
