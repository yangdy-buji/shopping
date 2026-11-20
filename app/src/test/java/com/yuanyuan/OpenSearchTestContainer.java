package com.yuanyuan;

import java.time.Duration;
import org.springframework.test.context.DynamicPropertyRegistrar;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;

/**
 * 测试共用的 OpenSearch 单节点容器（静态单例，同一 JVM 内各测试类共用一个实例；版本与 compose.yaml 一致，关闭安全插件）。
 * OpenSearch 没有 @ServiceConnection，用 {@link #registrar()} 注入 shop.search.opensearch.url。
 */
public final class OpenSearchTestContainer {

    public static final String IMAGE = "opensearchproject/opensearch:2.19.7";

    @SuppressWarnings("resource")
    private static final GenericContainer<?> CONTAINER = new GenericContainer<>(IMAGE)
            .withEnv("discovery.type", "single-node")
            .withEnv("DISABLE_SECURITY_PLUGIN", "true")
            .withEnv("DISABLE_INSTALL_DEMO_CONFIG", "true")
            .withEnv("OPENSEARCH_JAVA_OPTS", "-Xms256m -Xmx256m")
            .withExposedPorts(9200)
            .waitingFor(Wait.forHttp("/_cluster/health?wait_for_status=yellow&timeout=1s")
                    .forPort(9200)
                    .forStatusCode(200)
                    .withStartupTimeout(Duration.ofMinutes(3)))
            // 启动失败重试（platform-spi #388：Colima ssh 端口转发偶发超时）
            .withStartupAttempts(SharedContainers.STARTUP_ATTEMPTS);

    private OpenSearchTestContainer() {}

    public static synchronized String url() {
        if (!CONTAINER.isRunning()) {
            CONTAINER.start();
        }
        return "http://" + CONTAINER.getHost() + ":" + CONTAINER.getMappedPort(9200);
    }

    public static DynamicPropertyRegistrar registrar() {
        return registry -> registry.add("shop.search.opensearch.url", OpenSearchTestContainer::url);
    }
}
