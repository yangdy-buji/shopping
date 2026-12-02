package com.yuanyuan.selection.application.sources;

import com.yuanyuan.common.site.SiteIdentity;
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

/**
 * 平台默认提供方的调用上下文（运行时只为接入包造上下文；平台默认提供方由 selection 进程内直接调用）。没有凭证、令牌只在本次调用内缓存，预算由调用方给，
 * 参数取 {@code sel_source_config.settings}；截止时间 10 分钟（网页搜索一页是一次 AI 调用）。
 */
public final class PlatformContexts {

    /** 本站点的自营身份（变更 cn-#3）。 */
    public static BizContext biz() {
        return BizContext.of(SiteIdentity.self());
    }

    static final Duration DEADLINE = Duration.ofMinutes(10);

    private PlatformContexts() {}

    public static CallContext of(String code, Map<String, String> settings, CallBudget budget, Clock clock) {
        return new CallContext(
                biz(),
                new ConnectionRef("platform-" + code, "", ConnectionRef.Environment.LIVE),
                name -> Optional.empty(),
                new LocalTokens(),
                budget,
                settings,
                Deadline.after(clock, DEADLINE),
                clock);
    }

    /** 本次调用内的令牌缓存（平台默认提供方没有外部令牌，只为满足契约）。 */
    static final class LocalTokens implements TokenCache {
        private final Map<String, String> tokens = new ConcurrentHashMap<>();

        @Override
        public String get(String key, Supplier<Token> loader) {
            return tokens.computeIfAbsent(key, k -> loader.get().value());
        }

        @Override
        public void invalidate(String key) {
            tokens.remove(key);
        }
    }
}
