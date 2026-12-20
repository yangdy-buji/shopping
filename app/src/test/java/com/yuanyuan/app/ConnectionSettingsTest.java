package com.yuanyuan.app;

import static org.assertj.core.api.Assertions.assertThat;

import com.zaxxer.hikari.HikariConfig;
import java.io.IOException;
import java.time.Duration;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.env.YamlPropertySourceLoader;
import org.springframework.boot.tomcat.autoconfigure.TomcatServerProperties;
import org.springframework.core.env.MapPropertySource;
import org.springframework.core.env.PropertySource;
import org.springframework.core.env.StandardEnvironment;
import org.springframework.core.io.ClassPathResource;
import org.springframework.util.unit.DataSize;

/** 连接池与 Tomcat 的连接参数（review 2026-12-19 R-07）：application.yml 里的键绑得上、缺省值如约、环境变量能改。不起容器。 */
class ConnectionSettingsTest {

    static StandardEnvironment env(Map<String, Object> overrides) throws IOException {
        StandardEnvironment env = new StandardEnvironment();
        env.getPropertySources().addFirst(new MapPropertySource("overrides", overrides));
        for (PropertySource<?> ps :
                new YamlPropertySourceLoader().load("application.yml", new ClassPathResource("application.yml"))) {
            env.getPropertySources().addLast(ps);
        }
        return env;
    }

    static HikariConfig hikari(StandardEnvironment env) {
        return Binder.get(env)
                .bind("spring.datasource.hikari", HikariConfig.class)
                .get();
    }

    static TomcatServerProperties tomcat(StandardEnvironment env) {
        return Binder.get(env)
                .bind("server.tomcat", TomcatServerProperties.class)
                .get();
    }

    @Test
    void leakDetectionIsOffUnlessTheSwitchIsSet() throws IOException {
        HikariConfig byDefault = hikari(env(Map.of()));
        assertThat(byDefault.getLeakDetectionThreshold()).isZero();
        // 原有的池参数没被这次改动带偏
        assertThat(byDefault.getMaximumPoolSize()).isEqualTo(20);
        assertThat(byDefault.getConnectionTimeout()).isEqualTo(3000);

        assertThat(hikari(env(Map.of("DB_LEAK_DETECTION_MS", "15000"))).getLeakDetectionThreshold())
                .isEqualTo(15000);
    }

    @Test
    void tomcatConnectionTimeoutDefaultsToTwentySecondsAndIsAdjustable() throws IOException {
        TomcatServerProperties byDefault = tomcat(env(Map.of()));
        assertThat(byDefault.getConnectionTimeout()).isEqualTo(Duration.ofSeconds(20));
        assertThat(byDefault.getMaxSwallowSize()).isEqualTo(DataSize.ofMegabytes(12));

        assertThat(tomcat(env(Map.of("TOMCAT_CONNECTION_TIMEOUT", "5s"))).getConnectionTimeout())
                .isEqualTo(Duration.ofSeconds(5));
    }
}
