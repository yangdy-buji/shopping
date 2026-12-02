package com.yuanyuan.app.site;

import static org.assertj.core.api.Assertions.assertThat;

import com.yuanyuan.bmf.config.BizConfigRegistry;
import com.yuanyuan.bmf.spec.BizCodeHierarchy;
import com.yuanyuan.spi.runtime.EffectiveConfig;
import com.yuanyuan.spi.runtime.config.SpringBizConfigSource;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;
import org.springframework.boot.env.YamlPropertySourceLoader;
import org.springframework.core.env.PropertySource;
import org.springframework.core.env.StandardEnvironment;
import org.springframework.core.io.ClassPathResource;

/**
 * 美国站各业务身份合并后的能力配置基线（中国站设计 §5.4 第 1 条，变更 cn-#5）：根 {@code 2c} 的能力绑定下移到 {@code vsmall.2c} 前后，
 * 每个美国站身份合并出的值必须完全相同。只比路径与值，不比来源（下移后来源从 {@code 2c} 变成 {@code vsmall.2c} 是预期的）。
 * 基线在 {@code site/us-effective-config.txt}，改动绑定时同步改基线并在 PR 里说明。
 */
class SiteBindingsSnapshotTest {

    static final List<String> US_IDENTITIES = List.of(
            "vsmall.2c",
            "self.vsmall.2c",
            "dropship.self.vsmall.2c",
            "voucher.self.vsmall.2c",
            "credential.self.vsmall.2c");

    @Test
    void usIdentitiesMergeToTheBaseline() throws IOException {
        StandardEnvironment env = new StandardEnvironment();
        for (PropertySource<?> ps :
                new YamlPropertySourceLoader().load("application.yml", new ClassPathResource("application.yml"))) {
            env.getPropertySources().addLast(ps);
        }
        BizConfigRegistry registry =
                new BizConfigRegistry(new SpringBizConfigSource(env), () -> BizCodeHierarchy.DOMAIN);
        registry.refresh();

        String actual = US_IDENTITIES.stream()
                        .map(id -> "[" + id + "]\n"
                                + EffectiveConfig.explain(registry.current(), id).stream()
                                        .map(e -> e.path() + "=" + e.value())
                                        .sorted()
                                        .collect(Collectors.joining("\n")))
                        .collect(Collectors.joining("\n\n"))
                + "\n";
        String expected =
                new ClassPathResource("site/us-effective-config.txt").getContentAsString(StandardCharsets.UTF_8);
        assertThat(actual).isEqualTo(expected);
    }
}
