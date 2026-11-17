package com.yuanyuan.spi;

import java.time.Instant;
import java.util.Objects;
import java.util.function.Supplier;

/**
 * 平台提供的共享令牌缓存（web 与 worker 多副本共享，不重复换 token）。键由平台按连接隔离，业务包只给连接内的键名。
 */
public interface TokenCache {

    /**
     * 取令牌；没有或已过期时调用 {@code loader} 换新并缓存到 {@link Token#expiresAt()}。
     *
     * @param key 连接内的键名，如 {@code access-token}
     */
    String get(String key, Supplier<Token> loader);

    /** 令牌失效（如收到鉴权失败）后清除，下次 {@link #get} 重新换。 */
    void invalidate(String key);

    /**
     * @param value 令牌明文（{@code toString} 不输出）
     * @param expiresAt 过期时间
     */
    record Token(String value, Instant expiresAt) {
        public Token {
            Objects.requireNonNull(value, "value");
            Objects.requireNonNull(expiresAt, "expiresAt");
        }

        public boolean isExpired(Instant now) {
            return !now.isBefore(expiresAt);
        }

        @Override
        public String toString() {
            return "Token[value=***, expiresAt=" + expiresAt + "]";
        }
    }
}
