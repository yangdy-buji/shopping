package com.yuanyuan.spi.runtime.observe;

import com.yuanyuan.bmf.core.InvocationEvent;
import com.yuanyuan.bmf.core.InvocationListener;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import java.time.Duration;
import java.util.Locale;
import java.util.function.Function;

/**
 * SPI 调用指标（平台 SPI 计划 R1 步骤 6）：{@code shop.spi.calls{spi, plugin, biz, outcome}} 与 {@code shop.spi.duration{spi, plugin, biz, outcome}}。
 * {@code spi} 是契约或扩展点接口的简名，{@code plugin} 是包 code（平台默认实现为业务包名），{@code biz} 是请求的业务身份，
 * {@code outcome} 见 {@code SpiExceptions#outcome}。业务扩展调用经 bmf 的 {@link InvocationListener} 记录，提供方调用由运行时直接记录。
 */
public final class SpiMetrics implements InvocationListener {

    public static final String CALLS = "shop.spi.calls";
    public static final String DURATION = "shop.spi.duration";

    private final MeterRegistry registry;
    private final Function<String, String> pluginLabel;

    /** @param pluginLabel bmf 业务包名 → 指标里的包标签（包 code） */
    public SpiMetrics(MeterRegistry registry, Function<String, String> pluginLabel) {
        this.registry = registry;
        this.pluginLabel = pluginLabel;
    }

    public void record(String spi, String plugin, String biz, String outcome, long nanos) {
        if (registry == null) {
            return;
        }
        String b = biz == null ? "none" : biz;
        Counter.builder(CALLS)
                .description("SPI invocations by contract, package, business identity and outcome")
                .tag("spi", spi)
                .tag("plugin", plugin)
                .tag("biz", b)
                .tag("outcome", outcome)
                .register(registry)
                .increment();
        Timer.builder(DURATION)
                .description("SPI invocation duration including timeout and bulkhead guards")
                .tag("spi", spi)
                .tag("plugin", plugin)
                .tag("biz", b)
                .tag("outcome", outcome)
                .register(registry)
                .record(Duration.ofNanos(nanos));
    }

    @Override
    public void onInvocation(InvocationEvent event) {
        String outcome = event.outcome() == InvocationEvent.Outcome.FAILED && event.error() != null
                ? com.yuanyuan.spi.runtime.SpiExceptions.outcome(event.error())
                : event.outcome().name().toLowerCase(Locale.ROOT);
        record(
                event.spi().getSimpleName(),
                pluginLabel.apply(event.pluginName()),
                event.bizCode(),
                outcome,
                event.durationNanos());
    }
}
