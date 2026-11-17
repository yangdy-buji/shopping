package com.yuanyuan.plugin.template;

import static org.assertj.core.api.Assertions.assertThat;

import com.yuanyuan.bmf.plugin.BusinessPlugin;
import com.yuanyuan.spi.CapabilityProvider;
import com.yuanyuan.spi.HealthStatus;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.ServiceLoader;
import org.junit.jupiter.api.Test;

/**
 * 包的最小契约检查（平台 SPI 计划 R2）：运行时靠 ServiceLoader 发现包里的 {@link CapabilityProvider} 与 {@link BusinessPlugin}，
 * 这里按同样方式找一遍。R5 的 {@code shop-spi-tck} 落地后改为继承 TCK 基类（描述、能力声明与端口一致、契约版本范围）。
 */
class TemplatePackageTckTest {

    @Test
    void providerIsRegisteredForServiceLoaderWithAValidDescriptor() {
        List<CapabilityProvider> providers = ServiceLoader.load(CapabilityProvider.class).stream()
                .map(ServiceLoader.Provider::get)
                .filter(p -> p.getClass().getPackageName().equals(TemplateProvider.class.getPackageName()))
                .toList();

        assertThat(providers).singleElement().isInstanceOf(TemplateProvider.class);
        assertThat(providers.getFirst().descriptor().code()).isEqualTo(TemplateProvider.CODE);
        assertThat(providers.getFirst().descriptor().contractMajor()).isEqualTo(1);
    }

    @Test
    void healthIsUp() {
        Instant now = Instant.parse("2026-11-17T00:00:00Z");
        HealthStatus health = new TemplateProvider(Clock.fixed(now, ZoneOffset.UTC)).health(null);

        assertThat(health.state()).isEqualTo(HealthStatus.State.UP);
        assertThat(health.checkedAt()).isEqualTo(now);
    }

    @Test
    void packageDeclaresExactlyOneBusinessPluginForThePluginManager() {
        List<BusinessPlugin> plugins = ServiceLoader.load(BusinessPlugin.class).stream()
                .map(ServiceLoader.Provider::get)
                .filter(p -> p instanceof TemplatePlugin)
                .toList();

        assertThat(plugins).singleElement().extracting(BusinessPlugin::getName).isEqualTo("template");
    }
}
