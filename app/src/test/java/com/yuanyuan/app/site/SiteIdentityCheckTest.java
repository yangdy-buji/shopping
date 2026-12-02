package com.yuanyuan.app.site;

import static org.assertj.core.api.Assertions.assertThat;

import com.yuanyuan.bmf.config.BizConfigRegistry;
import com.yuanyuan.bmf.config.BizConfigSnapshot;
import com.yuanyuan.bmf.spec.BizCodeHierarchy;
import com.yuanyuan.spi.runtime.config.SpiConnections;
import com.yuanyuan.spi.runtime.config.SpringBizConfigSource;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.boot.env.YamlPropertySourceLoader;
import org.springframework.core.env.MapPropertySource;
import org.springframework.core.env.PropertySource;
import org.springframework.core.env.StandardEnvironment;
import org.springframework.core.io.ClassPathResource;

/** 启动时整身份校验（中国站设计 §5.3 第 2 条，变更 cn-#5、cn-#19）：美国站配置通过，缺绑定、连接不存在、站点身份未登记或停用时逐条报出。 */
class SiteIdentityCheckTest {

    static final List<SiteIdentityCheck.Identity> US_ROWS = List.of(
            row("2c"),
            row("vsmall.2c"),
            row("self.vsmall.2c"),
            row("voucher.self.vsmall.2c"),
            row("credential.self.vsmall.2c"),
            row("dropship.self.vsmall.2c"),
            row("2b"),
            row("voyageseek.2b"),
            row("self.voyageseek.2b"));

    @Test
    void usSiteConfigurationPasses() throws IOException {
        StandardEnvironment env = env(Map.of());
        assertThat(check(env, "vsmall.2c", US_ROWS)).isEmpty();
    }

    @Test
    void missingSiteIdentityPropertyIsReported() throws IOException {
        StandardEnvironment env = env(Map.of());
        List<String> v =
                SiteIdentityCheck.violations(null, "vsmall.2c", US_ROWS, registry(env), SpiConnections.from(env));
        assertThat(v)
                .containsExactly("shop.biz.site-identity is not configured (each deployment must declare its site)");
    }

    @Test
    void unregisteredOrDisabledSiteIdentityFails() throws IOException {
        StandardEnvironment env = env(Map.of());
        assertThat(check(env, "vsshop.2c", US_ROWS))
                .containsExactly("site identity vsshop.2c is not registered in biz_identity");
        List<SiteIdentityCheck.Identity> disabled = new ArrayList<>(US_ROWS);
        disabled.set(1, new SiteIdentityCheck.Identity("vsmall.2c", false));
        assertThat(check(env, "vsmall.2c", disabled)).containsExactly("site identity vsmall.2c is disabled");
    }

    @Test
    void siteWithoutBindingsReportsEveryOrderableIdentityAndCapability() throws IOException {
        // 中国站的身份已登记，但还没有在 vsshop.2c 上绑定任何能力：根 2c 不再提供绑定（cn-#5），每个身份三项都缺
        StandardEnvironment env = env(Map.of());
        List<SiteIdentityCheck.Identity> rows = new ArrayList<>(US_ROWS);
        rows.add(row("vsshop.2c"));
        rows.add(row("self.vsshop.2c"));
        rows.add(row("dropship.self.vsshop.2c"));
        rows.add(new SiteIdentityCheck.Identity("voucher.self.vsshop.2c", false));
        assertThat(check(env, "vsshop.2c", rows))
                .containsExactly(
                        "self.vsshop.2c: capabilities.payment.providers is empty",
                        "self.vsshop.2c: capabilities.logistics.providers is empty",
                        "self.vsshop.2c: capabilities.tax.providers is empty",
                        "dropship.self.vsshop.2c: capabilities.payment.providers is empty",
                        "dropship.self.vsshop.2c: capabilities.logistics.providers is empty",
                        "dropship.self.vsshop.2c: capabilities.tax.providers is empty");
    }

    @Test
    void unresolvableConnectionIsReported() throws IOException {
        // 身份上指了一个属于别的提供方的连接；未知连接 id 已由 spiBizConfig 校验拦下，这里拦「不属于该提供方」与无默认连接
        StandardEnvironment env = env(Map.of(
                "shop.biz.connections.cn-wx.provider",
                "wechat-pay",
                "shop.biz.identities[dropship.self.vsmall.2c].capabilities.tax.settings.stripe-tax.connection",
                "cn-wx"));
        assertThat(check(env, "vsmall.2c", US_ROWS))
                .containsExactly("dropship.self.vsmall.2c: tax.stripe-tax -> connection cn-wx belongs to wechat-pay,"
                        + " not stripe-tax");
    }

    @Test
    void describeListsEveryViolation() {
        assertThat(SiteIdentityCheck.describe("vsshop.2c", List.of("a", "b")))
                .isEqualTo("site identity check failed for vsshop.2c (design 23 §5.3, cn-#5):\n  - a\n  - b");
    }

    private static List<String> check(StandardEnvironment env, String site, List<SiteIdentityCheck.Identity> rows) {
        return SiteIdentityCheck.violations(site, site, rows, registry(env), SpiConnections.from(env));
    }

    private static SiteIdentityCheck.Identity row(String code) {
        return new SiteIdentityCheck.Identity(code, true);
    }

    private static BizConfigSnapshot registry(StandardEnvironment env) {
        BizConfigRegistry registry =
                new BizConfigRegistry(new SpringBizConfigSource(env), () -> BizCodeHierarchy.DOMAIN);
        return registry.refresh();
    }

    private static StandardEnvironment env(Map<String, Object> overrides) throws IOException {
        StandardEnvironment env = new StandardEnvironment();
        env.getPropertySources().addFirst(new MapPropertySource("overrides", overrides));
        for (PropertySource<?> ps :
                new YamlPropertySourceLoader().load("application.yml", new ClassPathResource("application.yml"))) {
            env.getPropertySources().addLast(ps);
        }
        return env;
    }
}
