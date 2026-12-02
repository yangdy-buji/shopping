package com.yuanyuan.selection.application;

import com.yuanyuan.selection.application.sources.PlatformContexts;
import com.yuanyuan.spi.CallBudget;
import com.yuanyuan.spi.CallContext;
import com.yuanyuan.spi.SpiException;
import com.yuanyuan.spi.runtime.SpiInvoker;
import com.yuanyuan.spi.runtime.plugin.PackageStatus;
import com.yuanyuan.spi.trend.TrendSourceProfile;
import com.yuanyuan.spi.trend.TrendSourceProvider;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.BiFunction;
import org.springframework.stereotype.Component;

/**
 * 已装配的热度来源（平台 SPI 计划 X1，待定 X1-2）：selection 的平台默认提供方（Spring bean，进程内直接调用）+ 运行时加载的接入包里的
 * {@link TrendSourceProvider}（经 {@link SpiInvoker} 按 code 调用，超时、熔断、类加载器隔离由运行时负责）。接入包来源按包里登记的提供方 code
 * 探测（不是热度来源的 code 运行时报 UNSUPPORTED，跳过），结果缓存 1 分钟。
 */
@Component
public class TrendSourceCatalog {

    static final Duration CACHE = Duration.ofMinutes(1);

    /**
     * @param platformDefault selection 内置
     * @param provider 平台默认提供方的实例；接入包来源为空（经运行时调用）
     */
    public record Source(
            String code,
            String name,
            boolean platformDefault,
            TrendSourceProfile profile,
            Set<String> capabilities,
            TrendSourceProvider provider) {}

    private final Map<String, TrendSourceProvider> platform = new LinkedHashMap<>();
    private final SpiInvoker spi;
    private final Clock clock;
    private volatile List<Source> cachedPackages = List.of();
    private volatile Instant cachedAt = Instant.EPOCH;

    TrendSourceCatalog(List<TrendSourceProvider> platformProviders, SpiInvoker spi, Clock clock) {
        platformProviders.stream()
                .sorted((a, b) -> a.descriptor().code().compareTo(b.descriptor().code()))
                .forEach(p -> platform.put(p.descriptor().code(), p));
        this.spi = spi;
        this.clock = clock;
    }

    /** 平台默认在前（按 code），再接接入包来源（按 code）。 */
    public List<Source> installed() {
        List<Source> out = new ArrayList<>();
        platform.values()
                .forEach(p -> out.add(new Source(
                        p.descriptor().code(),
                        p.descriptor().name(),
                        true,
                        p.profile(),
                        p.descriptor().capabilities(),
                        p)));
        out.addAll(packageSources());
        return out;
    }

    public Optional<Source> find(String code) {
        return installed().stream().filter(s -> s.code().equals(code)).findFirst();
    }

    public boolean isPlatformDefault(String code) {
        return platform.containsKey(code);
    }

    /** 调用来源：平台默认提供方用 selection 造的上下文（参数取来源配置），接入包经运行时（参数取连接配置）。 */
    public <R> R call(
            Source source,
            Map<String, String> settings,
            CallBudget budget,
            BiFunction<TrendSourceProvider, CallContext, R> fn) {
        if (source.platformDefault()) {
            return fn.apply(source.provider(), PlatformContexts.of(source.code(), settings, budget, clock));
        }
        return spi.provider(TrendSourceProvider.class, PlatformContexts.biz())
                .byCode(source.code())
                .call(fn);
    }

    /** 让缓存失效（测试与后台启停包后用）。 */
    public void refresh() {
        cachedAt = Instant.EPOCH;
    }

    private List<Source> packageSources() {
        Instant now = clock.instant();
        if (now.isBefore(cachedAt.plus(CACHE))) {
            return cachedPackages;
        }
        Set<String> codes = new LinkedHashSet<>();
        for (PackageStatus p : spi.packages()) {
            if (p.state() != PackageStatus.State.ACTIVE) {
                continue;
            }
            for (String entry : p.providers()) {
                int i = entry.lastIndexOf(':');
                String code = i < 0 ? entry : entry.substring(i + 1);
                if (!platform.containsKey(code)) {
                    codes.add(code);
                }
            }
        }
        List<Source> found = new ArrayList<>();
        for (String code : codes) {
            try {
                Source s = spi.provider(TrendSourceProvider.class, PlatformContexts.biz())
                        .byCode(code)
                        .call(p -> new Source(
                                code,
                                p.descriptor().name(),
                                false,
                                p.profile(),
                                p.descriptor().capabilities(),
                                null));
                found.add(s);
            } catch (SpiException e) {
                // 不是热度来源（或包刚被停用）
            }
        }
        found.sort((a, b) -> a.code().compareTo(b.code()));
        cachedPackages = List.copyOf(found);
        cachedAt = now;
        return cachedPackages;
    }
}
