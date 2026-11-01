package com.yuanyuan.web.buyer.auth;

import com.yuanyuan.common.crypto.Hashes;
import java.time.Duration;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

/**
 * 授权请求的临时状态（state、nonce、PKCE verifier、回跳地址），按 state 的哈希存 Redis，10 分钟有效、取出即删。
 * 不放在会话中：Apple 以跨站 form_post 回调，SameSite=Lax 的会话 Cookie 不会随之发送。
 */
@Component
class OidcStateStore {

    private static final Duration TTL = Duration.ofMinutes(10);

    private final StringRedisTemplate redis;
    private final JsonMapper json;

    OidcStateStore(StringRedisTemplate redis, JsonMapper json) {
        this.redis = redis;
        this.json = json;
    }

    void save(OidcClient.Pending pending) {
        redis.opsForValue().set(key(pending.state()), json.writeValueAsString(pending), TTL);
    }

    /** 取出并删除；不存在（过期、重放、伪造的 state）返回 null。 */
    OidcClient.Pending take(String state) {
        if (state == null || state.isBlank()) {
            return null;
        }
        String v = redis.opsForValue().getAndDelete(key(state));
        return v == null ? null : json.readValue(v, OidcClient.Pending.class);
    }

    private static String key(String state) {
        return "auth:oidc-state:" + Hashes.sha256Hex(state);
    }
}
