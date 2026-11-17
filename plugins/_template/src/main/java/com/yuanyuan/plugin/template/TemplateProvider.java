package com.yuanyuan.plugin.template;

import com.yuanyuan.spi.CallContext;
import com.yuanyuan.spi.CapabilityProvider;
import com.yuanyuan.spi.HealthStatus;
import com.yuanyuan.spi.ProviderDescriptor;
import java.time.Clock;
import java.util.Set;

/**
 * 模板提供方。真实接入包改为实现契约的入口接口（如 {@code PaymentProvider}，带 {@code @SpiContract}），在
 * {@code META-INF/services/com.yuanyuan.spi.CapabilityProvider} 里登记，并在 POM 的 {@code spiRequires} 写明契约版本范围。
 *
 * <p>包代码不依赖平台模块与 Spring 容器；跨边界只传契约类型与 JDK 类型；不自建线程、不调用 {@code System.exit}。
 */
public final class TemplateProvider implements CapabilityProvider {

    public static final String CODE = "template";

    private final Clock clock;

    /** ServiceLoader 用的无参构造。 */
    public TemplateProvider() {
        this(Clock.systemUTC());
    }

    TemplateProvider(Clock clock) {
        this.clock = clock;
    }

    @Override
    public ProviderDescriptor descriptor() {
        return new ProviderDescriptor(CODE, "Package template", "1.0", Set.of());
    }

    @Override
    public HealthStatus health(CallContext ctx) {
        return HealthStatus.up(clock.instant());
    }
}
