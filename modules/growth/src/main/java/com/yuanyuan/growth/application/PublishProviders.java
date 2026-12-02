package com.yuanyuan.growth.application;

import com.yuanyuan.common.site.SiteIdentity;
import com.yuanyuan.spi.BizContext;
import com.yuanyuan.spi.CallContext;
import com.yuanyuan.spi.SpiException;
import com.yuanyuan.spi.publish.PublisherProfile;
import com.yuanyuan.spi.publish.PublisherProvider;
import com.yuanyuan.spi.runtime.SpiInvoker;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.BiFunction;
import org.springframework.stereotype.Component;

/**
 * 发布提供方（平台 SPI 计划 G3）：业务身份 {@code self.vsmall.2c} 沿身份链绑定的提供方顺序（application.yml
 * {@code biz.identities."[2c]".capabilities.publish.providers}，用户决定 G3-2：[ayrshare, zernio] = 主用、备用）与按 code 调用。
 * 声明（profile）按 code 缓存 5 分钟。主备路由与「已发出不换家」在 {@link PublishExecutor}。
 */
@Component
public class PublishProviders {

    /** 本站点的自营身份（变更 cn-#3）。 */
    public static BizContext biz() {
        return BizContext.of(SiteIdentity.self());
    }

    static final String PROVIDERS_PATH = "capabilities.publish.providers";
    static final Duration PROFILE_TTL = Duration.ofMinutes(5);

    private record Cached(PublisherProfile profile, String name, Instant at) {}

    private final SpiInvoker spi;
    private final Clock clock;
    private final Map<String, Cached> profiles = new ConcurrentHashMap<>();

    PublishProviders(SpiInvoker spi, Clock clock) {
        this.spi = spi;
        this.clock = clock;
    }

    /** 绑定顺序（主用在前）；没有配置为空。 */
    public List<String> boundCodes() {
        return spi.effectiveConfig(biz().identity().code()).stream()
                .filter(e -> e.path().equals(PROVIDERS_PATH))
                .findFirst()
                .map(e -> Arrays.stream(e.value().split(","))
                        .map(String::strip)
                        .filter(s -> !s.isEmpty())
                        .toList())
                .orElse(List.of());
    }

    /** 提供方声明；包未加载或不可用为空。 */
    public Optional<PublisherProfile> profile(String code) {
        return cached(code).map(Cached::profile);
    }

    public String displayName(String code) {
        return cached(code).map(Cached::name).orElse(code);
    }

    private Optional<Cached> cached(String code) {
        Instant now = clock.instant();
        Cached c = profiles.get(code);
        if (c != null && now.isBefore(c.at().plus(PROFILE_TTL))) {
            return Optional.of(c);
        }
        try {
            Cached fresh = spi.provider(PublisherProvider.class, biz())
                    .byCode(code)
                    .call(p -> new Cached(p.profile(), p.descriptor().name(), now));
            profiles.put(code, fresh);
            return Optional.of(fresh);
        } catch (SpiException e) {
            profiles.remove(code);
            return Optional.empty();
        }
    }

    /** 按 code 调用（超时、熔断、类加载器隔离由运行时负责；异常已翻译成 {@link SpiException}）。 */
    public <R> R call(String code, BiFunction<PublisherProvider, CallContext, R> fn) {
        return spi.provider(PublisherProvider.class, biz()).byCode(code).call(fn);
    }

    /** 测试与后台启停包后清缓存。 */
    public void refresh() {
        profiles.clear();
    }
}
