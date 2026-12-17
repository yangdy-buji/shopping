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
        SiteBrand.resetForTest();
        SiteIdentity.resetForTest();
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

    @Test
    void brandIsReadFromTheSiteIdentityAlongTheChain() {
        StandardEnvironment env = new StandardEnvironment();
        env.getPropertySources()
                .addFirst(new MapPropertySource(
                        "brand",
                        Map.of(
                                "shop.biz.site-identity", "vsshop.2c",
                                "shop.biz.identities[vsmall.2c].settings.brand.name", "VS Goods",
                                "shop.biz.identities[vsshop.2c].settings.brand.wordmark", "vsshop.cn",
                                "shop.biz.identities.2c.settings.brand.name", "Root Brand")));
        new SiteEnvironmentPostProcessor().postProcessEnvironment(env, null);
        // 名称在 vsshop.2c 上没配，沿链取根身份 2c；字标取自己的；不会拿到兄弟身份 vsmall.2c 的
        assertThat(SiteBrand.name()).isEqualTo("Root Brand");
        assertThat(SiteBrand.wordmark()).isEqualTo("vsshop.cn");
    }

    @Test
    void noBrandConfiguredLeavesTheUsDefaults() {
        StandardEnvironment env = new StandardEnvironment();
        env.getPropertySources().addFirst(new MapPropertySource("site", Map.of("shop.biz.site-identity", "vsmall.2c")));
        new SiteEnvironmentPostProcessor().postProcessEnvironment(env, null);
        assertThat(SiteBrand.initialized()).isFalse();
        assertThat(SiteBrand.name()).isEqualTo("VS Goods");
    }
}
