package com.yuanyuan;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.sun.net.httpserver.HttpServer;
import com.yuanyuan.agent.api.AssetApi;
import com.yuanyuan.agent.api.AssetApi.AssetFilter;
import com.yuanyuan.agent.api.AssetApi.AssetView;
import com.yuanyuan.agent.application.AgentTestAccess;
import com.yuanyuan.common.Money;
import com.yuanyuan.config.application.DbFeatureFlags;
import com.yuanyuan.supply.api.SourceCatalogApi;
import com.yuanyuan.supply.api.SourceCatalogApi.ImportSourceProductCommand;
import com.yuanyuan.supply.api.SourceCatalogApi.VariantInput;
import com.yuanyuan.supply.api.SupplierAdminApi;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.ApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.ActiveProfiles;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.mysql.MySQLContainer;

/**
 * 素材外部图片转存拒绝内网地址（平台 SPI 计划 G1b，platform-spi #731）：默认配置（不允许私网主机），回环、10.x、云元数据地址
 * 一律直接 FAILED（BLOCKED_ADDRESS、只尝试一次、不重试），没有对象 key，本地服务一次请求都没收到。
 * 单独一个上下文：{@link AssetRehostIntegrationTest} 为了用本地图片服务打开了 allow-private-hosts。
 */
@SpringBootTest(properties = {"spring.flyway.enabled=true", "management.server.port=0"})
@ActiveProfiles({"web", "test"})
class AssetRehostPrivateAddressIntegrationTest {

    @TestConfiguration(proxyBeanMethods = false)
    static class Infra {
        @Bean
        @ServiceConnection
        MySQLContainer mysql() {
            return SharedMySql.database();
        }

        @Bean
        @ServiceConnection(name = "redis")
        GenericContainer<?> redis() {
            return new GenericContainer<>("redis:7.4-alpine").withExposedPorts(6379);
        }
    }

    @Autowired
    AssetApi assets;

    @Autowired
    SourceCatalogApi catalog;

    @Autowired
    SupplierAdminApi suppliers;

    @Autowired
    JdbcClient jdbc;

    @Autowired
    DbFeatureFlags flags;

    @Autowired
    ApplicationContext ctx;

    @Test
    void privateAddressesAreRejectedWithoutRetry() throws Exception {
        AtomicInteger hits = new AtomicInteger();
        HttpServer local = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        local.createContext("/", ex -> {
            hits.incrementAndGet();
            byte[] b = {(byte) 0x89, 'P', 'N', 'G'};
            ex.sendResponseHeaders(200, b.length);
            try (OutputStream out = ex.getResponseBody()) {
                out.write(b);
            }
            ex.close();
        });
        local.start();
        try {
            jdbc.sql("UPDATE feature_flag SET enabled = 1 WHERE flag_key = 'agent.assets'")
                    .update();
            flags.invalidate();
            long s = suppliers.createSupplier(new SupplierAdminApi.SaveSupplierCommand(
                    "G1BP" + (System.nanoTime() % 1000000),
                    "G1b private supplier",
                    "manual",
                    Set.of("DROPSHIP_TO_CONSUMER"),
                    "OFFLINE",
                    "US",
                    null,
                    3,
                    null,
                    1L));
            List<String> urls = List.of(
                    "http://127.0.0.1:" + local.getAddress().getPort() + "/a.png",
                    "http://localhost:" + local.getAddress().getPort() + "/b.png",
                    "http://10.0.0.8/c.png",
                    "http://169.254.169.254/latest/meta-data/iam");
            catalog.importProduct(new ImportSourceProductCommand(
                    s,
                    "G1B-PRIV",
                    "Private lamp",
                    null,
                    Map.of(),
                    List.of(new VariantInput(
                            "G1B-PRIV-V1", "SKU-G1B-PRIV", Map.of(), 500, null, null, Money.usd("7.50"))),
                    1L,
                    urls));
            AssetFilter filter = new AssetFilter(AssetApi.SOURCE_SUPPLIER_PREFIX + s, null, null, null, 1, 100);
            await().atMost(Duration.ofSeconds(20))
                    .until(() -> assets.list(filter).items().size() == urls.size());

            while (AgentTestAccess.rehostDueAssets(ctx) > 0) {
                // 处理完全部到期行
            }

            List<AssetView> rows = assets.list(filter).items();
            assertThat(rows).hasSize(4).allSatisfy(a -> {
                assertThat(a.rehostStatus()).isEqualTo("FAILED");
                assertThat(a.s3Key()).isNull();
                assertThat(a.sha256()).isNull();
                Map<String, Object> q = jdbc.sql("SELECT attempts, failure FROM agt_asset_rehost WHERE asset_id = ?")
                        .param(a.assetId())
                        .query()
                        .singleRow();
                assertThat(q).containsEntry("attempts", 1).containsEntry("failure", "BLOCKED_ADDRESS");
            });
            assertThat(hits).hasValue(0);
        } finally {
            local.stop(0);
        }
    }
}
