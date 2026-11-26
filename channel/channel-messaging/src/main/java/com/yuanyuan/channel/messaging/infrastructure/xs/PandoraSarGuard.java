package com.yuanyuan.channel.messaging.infrastructure.xs;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.Optional;
import org.apache.commons.logging.Log;
import org.springframework.boot.EnvironmentPostProcessor;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.logging.DeferredLogFactory;
import org.springframework.core.Ordered;
import org.springframework.core.env.ConfigurableEnvironment;
import org.springframework.core.env.MapPropertySource;

/**
 * Pandora 启动守卫（变更 b2b-#40）：{@code pandora.enabled=true} 而 {@code pandora.sar-path} 不是解压后的 SAR 目录（绝对路径，含 {@code lib/} 与
 * {@code plugins/plugin-light-rpc/}）时，关掉 Pandora 与 RPC 自动配置并告警。否则 Starter 加载容器失败会让整个应用起不来——发信可降级，不能连累
 * 零售与 B2B 的其他功能。Nacos 或 xs 不可用不在这里处理：容器照常加载，调用时记临时失败。
 */
public class PandoraSarGuard implements EnvironmentPostProcessor, Ordered {

    static final String SOURCE = "pandoraSarGuard";
    static final String RPC_PLUGIN = "plugin-light-rpc";

    private final Log log;

    public PandoraSarGuard(DeferredLogFactory logs) {
        this.log = logs.getLog(PandoraSarGuard.class);
    }

    @Override
    public void postProcessEnvironment(ConfigurableEnvironment env, SpringApplication application) {
        if (!Boolean.parseBoolean(env.getProperty("pandora.enabled", "false").trim())) {
            return;
        }
        Optional<String> problem = problem(env.getProperty("pandora.sar-path", ""));
        if (problem.isEmpty()) {
            return;
        }
        env.getPropertySources()
                .addFirst(new MapPropertySource(
                        SOURCE, Map.of("pandora.enabled", "false", "pandora.rpc.enabled", "false")));
        log.warn("Pandora disabled: " + problem.get() + "; B2B mail via xs (B2B_MAIL_CONNECTION=xs-b2b) will fail"
                + " temporarily and be retried");
    }

    /** SAR 目录不可用的原因；可用时为空。 */
    static Optional<String> problem(String sarPath) {
        String p = sarPath == null ? "" : sarPath.trim();
        if (p.isEmpty()) {
            return Optional.of("pandora.sar-path is empty");
        }
        Path sar = Path.of(p);
        if (!sar.isAbsolute()) {
            return Optional.of("pandora.sar-path must be an absolute path: " + p);
        }
        if (!Files.isDirectory(sar.resolve("lib"))
                || !Files.isDirectory(sar.resolve("plugins").resolve(RPC_PLUGIN))) {
            return Optional.of(
                    "pandora.sar-path is not an extracted SAR directory (lib/, plugins/" + RPC_PLUGIN + "/): " + p);
        }
        return Optional.empty();
    }

    /** 在配置文件读完之后（ConfigData 的顺序是 HIGHEST_PRECEDENCE + 10）。 */
    @Override
    public int getOrder() {
        return Ordered.LOWEST_PRECEDENCE;
    }
}
