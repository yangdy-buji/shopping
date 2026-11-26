package com.yuanyuan.channel.messaging.infrastructure.xs;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.logging.DeferredLogs;
import org.springframework.core.env.MapPropertySource;
import org.springframework.core.env.StandardEnvironment;

/** 去掉 Pandora Starter 按 envSign 自动加的 profile（变更 b2b-#40 评审 L2：实测 SPRING_PROFILES_ACTIVE=migrate 时激活了 default, migrate）。 */
class PandoraProfileGuardTest {

    StandardEnvironment run(String envSign, Map<String, Object> props, String... active) {
        StandardEnvironment env = new StandardEnvironment();
        env.getPropertySources().addFirst(new MapPropertySource("test", props));
        env.setActiveProfiles(active);
        new PandoraProfileGuard(new DeferredLogs(), () -> envSign).postProcessEnvironment(env, new SpringApplication());
        return env;
    }

    @Test
    void theAutoActivatedEnvSignProfileIsRemoved() {
        StandardEnvironment env = run("default", Map.of("spring.profiles.active", "migrate"), "default", "migrate");
        assertThat(env.getActiveProfiles()).containsExactly("migrate");
    }

    @Test
    void withoutExplicitProfilesNothingStaysActive() {
        assertThat(run("default", Map.of(), "default").getActiveProfiles()).isEmpty();
        assertThat(run("staging", Map.of("spring.profiles.active", "web"), "staging", "web")
                        .getActiveProfiles())
                .containsExactly("web");
    }

    @Test
    void explicitlyRequestedProfilesAreKept() {
        assertThat(run("default", Map.of("spring.profiles.active", "web, default"), "default", "web")
                        .getActiveProfiles())
                .containsExactly("default", "web");
        assertThat(run("staging", Map.of("spring.profiles.include", "staging"), "staging")
                        .getActiveProfiles())
                .containsExactly("staging");
        assertThat(run("", Map.of(), "web").getActiveProfiles()).containsExactly("web");
        assertThat(run("prod", Map.of(), "web").getActiveProfiles()).containsExactly("web");
    }
}
