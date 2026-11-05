package com.yuanyuan.common.resilience;

import io.github.resilience4j.circuitbreaker.CallNotPermittedException;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreakerConfig;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Duration;
import java.util.function.Predicate;
import java.util.function.Supplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.env.Environment;

/**
 * 外部渠道熔断（非功能与安全基线 §4：1 分钟内失败率 50% 打开；变更 iteration-5 #450）。每个渠道一个实例，状态在进程内，web 与 worker 各自判断。
 *
 * <p>语义：
 * <ul>
 *   <li>只挡新请求：打开时不发出请求，抛调用方传入的 {@code rejected}（渠道模块翻译成该渠道现有的“暂不可用”异常），
 *       {@code CallNotPermittedException} 不离开渠道模块，这样下游的重试、降级、幂等路径不用改；
 *   <li>结果未知（超时、5xx）只累计失败，原异常照常抛出，调用方的幂等与补偿不变。“被熔断挡下”与“结果未知”对调用方是同一个可重试错误，保守且安全；
 *   <li>业务结果（卡被拒、参数错、状态不符）不算失败，由 {@code outage} 判定。
 * </ul>
 * 指标：{@code shop_channel_breaker_state{channel}}（0 关闭、1 半开、2 打开）、{@code shop_channel_breaker_rejected_total{channel}}，启动时预注册。
 * 打开等待结束后自动转半开，所以没有流量时状态也不会一直停在“打开”，告警能恢复。
 */
public final class ChannelCircuitBreaker {

    private static final Logger log = LoggerFactory.getLogger(ChannelCircuitBreaker.class);

    /**
     * @param failureRatePercent 失败率阈值
     * @param minimumCalls 窗口内至少这么多次调用才计算失败率（低流量时少量失败不打开）
     * @param openWait 打开多久后转半开
     * @param halfOpenCalls 半开放行几次试探
     */
    public record Settings(
            boolean enabled,
            Duration window,
            float failureRatePercent,
            int minimumCalls,
            Duration openWait,
            int halfOpenCalls) {

        /** 基线默认：1 分钟窗口、50%、至少 10 次、打开 30 秒、半开试探 3 次。 */
        public static Settings defaults() {
            return new Settings(true, Duration.ofMinutes(1), 50f, 10, Duration.ofSeconds(30), 3);
        }

        /** 读 shop.channel.breaker.{channel}.*，缺省取 shop.channel.breaker.*，再缺省取 {@link #defaults()}。时长用 ISO-8601（PT30S）。 */
        public static Settings from(Environment env, String channel) {
            Settings d = defaults();
            return new Settings(
                    read(env, channel, "enabled", Boolean.class, d.enabled()),
                    Duration.parse(read(
                            env, channel, "window", String.class, d.window().toString())),
                    read(env, channel, "failure-rate", Float.class, d.failureRatePercent()),
                    read(env, channel, "minimum-calls", Integer.class, d.minimumCalls()),
                    Duration.parse(read(
                            env,
                            channel,
                            "open-wait",
                            String.class,
                            d.openWait().toString())),
                    read(env, channel, "half-open-calls", Integer.class, d.halfOpenCalls()));
        }

        private static <T> T read(Environment env, String channel, String key, Class<T> type, T fallback) {
            T common = env.getProperty("shop.channel.breaker." + key, type, fallback);
            return env.getProperty("shop.channel.breaker." + channel + "." + key, type, common);
        }
    }

    private final String channel;
    private final boolean enabled;
    private final CircuitBreaker breaker;
    private final Supplier<? extends RuntimeException> rejected;
    private final Counter rejectedCounter;

    /**
     * @param outage 这个异常是否说明渠道不可用（计入失败率）
     * @param rejected 打开时抛出的异常（该渠道现有的暂不可用异常）
     * @param meters 可为空（单测）
     */
    public ChannelCircuitBreaker(
            String channel,
            Settings settings,
            Predicate<Throwable> outage,
            Supplier<? extends RuntimeException> rejected,
            MeterRegistry meters) {
        this.channel = channel;
        this.enabled = settings.enabled();
        this.rejected = rejected;
        this.breaker = CircuitBreaker.of(
                "channel-" + channel,
                CircuitBreakerConfig.custom()
                        .slidingWindowType(CircuitBreakerConfig.SlidingWindowType.TIME_BASED)
                        .slidingWindowSize((int) Math.max(1, settings.window().toSeconds()))
                        .failureRateThreshold(settings.failureRatePercent())
                        .minimumNumberOfCalls(settings.minimumCalls())
                        .waitDurationInOpenState(settings.openWait())
                        .permittedNumberOfCallsInHalfOpenState(settings.halfOpenCalls())
                        .automaticTransitionFromOpenToHalfOpenEnabled(true)
                        .recordException(outage)
                        .build());
        this.breaker
                .getEventPublisher()
                .onStateTransition(e -> log.warn(
                        "channel circuit breaker {}: {}",
                        channel,
                        e.getStateTransition().name()));
        if (meters != null) {
            Gauge.builder("shop.channel.breaker.state", this, ChannelCircuitBreaker::stateCode)
                    .description("Channel circuit breaker state: 0 closed, 1 half open, 2 open")
                    .tag("channel", channel)
                    .register(meters);
            this.rejectedCounter = Counter.builder("shop.channel.breaker.rejected")
                    .description("Requests rejected by an open channel circuit breaker")
                    .tag("channel", channel)
                    .register(meters);
        } else {
            this.rejectedCounter = null;
        }
    }

    /** 经熔断执行。关闭配置时直接调用。 */
    public <T> T call(Supplier<T> request) {
        if (!enabled) {
            return request.get();
        }
        try {
            return breaker.executeSupplier(request);
        } catch (CallNotPermittedException e) {
            if (rejectedCounter != null) {
                rejectedCounter.increment();
            }
            throw rejected.get();
        }
    }

    public void run(Runnable request) {
        call(() -> {
            request.run();
            return null;
        });
    }

    /** 是否放行新请求（只读，不占半开名额）：调用方在写本地“已提交”状态之前先看一眼，确定发不出去就不留下处理中的尝试。 */
    public boolean accepting() {
        return !enabled || stateCode() != 2;
    }

    public String channel() {
        return channel;
    }

    /** CLOSED / OPEN / HALF_OPEN。 */
    public String state() {
        return breaker.getState().name();
    }

    /** 0 关闭、1 半开、2 打开。 */
    public int stateCode() {
        return switch (breaker.getState()) {
            case OPEN, FORCED_OPEN -> 2;
            case HALF_OPEN -> 1;
            default -> 0;
        };
    }
}
