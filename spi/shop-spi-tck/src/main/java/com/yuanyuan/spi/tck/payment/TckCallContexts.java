package com.yuanyuan.spi.tck.payment;

import com.yuanyuan.spi.BizContext;
import com.yuanyuan.spi.CallBudget;
import com.yuanyuan.spi.CallContext;
import com.yuanyuan.spi.ConnectionRef;
import com.yuanyuan.spi.Deadline;
import com.yuanyuan.spi.TokenCache;
import java.time.Clock;
import java.time.Duration;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;

/** TCK 里构造 {@link CallContext}：连接 {@code tck}（沙箱）、给定凭证与参数、进程内令牌缓存。 */
public final class TckCallContexts {

    private TckCallContexts() {}

    public static CallContext of(Map<String, String> credentials, Map<String, String> settings) {
        return of("tck", credentials, settings, new MapTokenCache());
    }

    public static CallContext of(
            String connectionId, Map<String, String> credentials, Map<String, String> settings, TokenCache tokens) {
        Clock clock = Clock.systemUTC();
        Map<String, String> creds = Map.copyOf(credentials);
        return new CallContext(
                BizContext.of("vsmall.2c"),
                new ConnectionRef(connectionId, "", ConnectionRef.Environment.SANDBOX),
                name -> Optional.ofNullable(creds.get(name)).filter(v -> !v.isBlank()),
                tokens,
                CallBudget.unlimited(),
                settings,
                Deadline.after(clock, Duration.ofMinutes(1)),
                clock);
    }

    /** 最简单的令牌缓存：过期才换。 */
    public static final class MapTokenCache implements TokenCache {
        private final Map<String, Token> tokens = new ConcurrentHashMap<>();

        @Override
        public String get(String key, Supplier<Token> loader) {
            Token t = tokens.get(key);
            if (t == null || t.isExpired(java.time.Instant.now())) {
                t = loader.get();
                tokens.put(key, t);
            }
            return t.value();
        }

        @Override
        public void invalidate(String key) {
            tokens.remove(key);
        }
    }
}
