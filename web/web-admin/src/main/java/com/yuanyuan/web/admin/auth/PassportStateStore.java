package com.yuanyuan.web.admin.auth;

import java.time.Duration;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

/**
 * 员工 Passport 登录的授权请求临时状态（state、nonce、PKCE verifier、回跳路径；计划 Task 3）：Redis 键 {@code admin-oidc:<state>}，
 * 10 分钟有效，取出即删（一次性，过期、重放、伪造的 state 都取不到）。写法同买家端 {@code OidcStateStore}。
 */
@Component
class PassportStateStore {

    static final Duration TTL = Duration.ofMinutes(10);
    static final String PREFIX = "admin-oidc:";

    private final StringRedisTemplate redis;
    private final JsonMapper json;

    PassportStateStore(StringRedisTemplate redis, JsonMapper json) {
        this.redis = redis;
        this.json = json;
    }

    void save(PassportOidc.Pending pending) {
        redis.opsForValue().set(PREFIX + pending.state(), json.writeValueAsString(pending), TTL);
    }

    /** 取出并删除；不存在返回 null。 */
    PassportOidc.Pending take(String state) {
        if (state == null || state.isBlank() || state.length() > 128) {
            return null;
        }
        String v = redis.opsForValue().getAndDelete(PREFIX + state);
        return v == null ? null : json.readValue(v, PassportOidc.Pending.class);
    }
}
