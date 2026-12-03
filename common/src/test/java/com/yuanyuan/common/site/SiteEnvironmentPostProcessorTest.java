package com.yuanyuan.common.site;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.ZoneId;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.core.env.MapPropertySource;
import org.springframework.core.env.StandardEnvironment;

/** 站点业务日时区从配置写入 SiteContext（中国站设计 §5.2，变更 cn-#2、cn-#23）。 */
class SiteEnvironmentPostProcessorTest {

    @AfterEach
    void reset() {
        SiteContext.resetForTest();
    }

    @Test
    void configuredZoneIsWrittenToSiteContext() {
        StandardEnvironment env = new StandardEnvironment();
        env.getPropertySources()
                .addFirst(new MapPropertySource("cn", Map.of("shop.site.business-zone", "Asia/Shanghai")));
        new SiteEnvironmentPostProcessor().postProcessEnvironment(env, null);
        assertThat(SiteContext.businessZone()).isEqualTo(ZoneId.of("Asia/Shanghai"));
        assertThat(env.resolvePlaceholders("${shop.site.business-zone}")).isEqualTo("Asia/Shanghai");
    }

    @Test
    void missingZoneGetsADefaultPropertySoSchedulerPlaceholdersResolve() {
        StandardEnvironment env = new StandardEnvironment();
        new SiteEnvironmentPostProcessor().postProcessEnvironment(env, null);
        assertThat(env.resolvePlaceholders("${shop.site.business-zone}")).isEqualTo("America/Los_Angeles");
        assertThat(SiteContext.businessZone()).isEqualTo(ZoneId.of("America/Los_Angeles"));
    }

    @Test
    void configuredCountryIsWrittenToSiteContext() {
        StandardEnvironment env = new StandardEnvironment();
        env.getPropertySources().addFirst(new MapPropertySource("cn", Map.of("shop.site.country", "CN")));
        new SiteEnvironmentPostProcessor().postProcessEnvironment(env, null);
        assertThat(SiteContext.country()).isEqualTo("CN");
    }
}
