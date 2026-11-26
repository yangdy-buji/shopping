package com.yuanyuan.channel.messaging.infrastructure.xs;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.logging.DeferredLogs;
import org.springframework.core.env.MapPropertySource;
import org.springframework.core.env.StandardEnvironment;

/** Pandora 启动守卫（变更 b2b-#40）：SAR 目录不可用时关掉 Pandora，应用照常启动。 */
class PandoraSarGuardTest {

    @TempDir
    Path tmp;

    StandardEnvironment env(Map<String, Object> props) {
        StandardEnvironment env = new StandardEnvironment();
        env.getPropertySources().addFirst(new MapPropertySource("test", props));
        new PandoraSarGuard(new DeferredLogs()).postProcessEnvironment(env, new SpringApplication());
        return env;
    }

    Path sar() throws IOException {
        Path sar = tmp.resolve("mw.sar");
        Files.createDirectories(sar.resolve("lib"));
        Files.createDirectories(sar.resolve("plugins/plugin-light-rpc"));
        return sar;
    }

    @Test
    void anExtractedSarKeepsPandoraOn() throws IOException {
        StandardEnvironment env = env(Map.of("pandora.enabled", "true", "pandora.sar-path", sar().toString()));
        assertThat(env.getProperty("pandora.enabled")).isEqualTo("true");
        assertThat(env.getPropertySources().contains(PandoraSarGuard.SOURCE)).isFalse();
    }

    @Test
    void aMissingZipOrRelativeSarTurnsPandoraOff() throws IOException {
        Path zip = Files.writeString(tmp.resolve("mw.sar.zip"), "PK");
        for (String path : new String[] {"", tmp.resolve("missing").toString(), zip.toString(), "mw.sar"}) {
            StandardEnvironment env = env(Map.of("pandora.enabled", "true", "pandora.sar-path", path));
            assertThat(env.getProperty("pandora.enabled")).as(path).isEqualTo("false");
            assertThat(env.getProperty("pandora.rpc.enabled")).as(path).isEqualTo("false");
        }
        assertThat(PandoraSarGuard.problem("mw.sar")).get().asString().contains("absolute");
        assertThat(PandoraSarGuard.problem(zip.toString())).get().asString().contains("not an extracted SAR directory");
    }

    @Test
    void disabledPandoraIsLeftAlone() {
        StandardEnvironment env = env(Map.of("pandora.sar-path", "/nowhere"));
        assertThat(env.getProperty("pandora.enabled")).isNull();
        assertThat(env.getPropertySources().contains(PandoraSarGuard.SOURCE)).isFalse();
    }
}
