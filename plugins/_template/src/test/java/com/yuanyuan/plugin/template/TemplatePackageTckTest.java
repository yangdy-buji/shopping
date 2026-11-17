package com.yuanyuan.plugin.template;

import static org.assertj.core.api.Assertions.assertThat;

import com.yuanyuan.spi.HealthStatus;
import com.yuanyuan.spi.tck.PackageTck;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import org.junit.jupiter.api.Test;

/**
 * 模板包的契约测试：继承 {@link PackageTck}（清单、服务登记、包名、依赖、描述、契约版本范围、能力与端口；平台 SPI 计划 R5）。
 * 类名以 {@code TckTest} 结尾，由 plugins/pom.xml 的 {@code plugin-tck} 执行在 package 之后运行。
 *
 * <p>模板不实现契约、不声明能力，所以不覆盖 {@code contractSpecs()}；实现了契约的包覆盖它，交出该契约的 {@code ContractSpec}。
 */
class TemplatePackageTckTest extends PackageTck {

    @Test
    void providerIsTheTemplateProbe() {
        assertThat(packageUnderTest().providers()).singleElement().isInstanceOf(TemplateProvider.class);
        assertThat(packageUnderTest().providers().getFirst().descriptor().code())
                .isEqualTo(TemplateProvider.CODE);
        assertThat(packageUnderTest().code()).isEqualTo("template");
        assertThat(packageUnderTest().type()).isEqualTo("connector");
        assertThat(packageUnderTest().spiRequires()).isEmpty();
    }

    @Test
    void healthIsUp() {
        Instant now = Instant.parse("2026-11-17T00:00:00Z");
        HealthStatus health = new TemplateProvider(Clock.fixed(now, ZoneOffset.UTC)).health(null);

        assertThat(health.state()).isEqualTo(HealthStatus.State.UP);
        assertThat(health.checkedAt()).isEqualTo(now);
    }
}
