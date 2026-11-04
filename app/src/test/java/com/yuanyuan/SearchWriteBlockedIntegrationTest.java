package com.yuanyuan;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;

import com.yuanyuan.common.DomainEvent;
import com.yuanyuan.events.product.ProductChangeType;
import com.yuanyuan.events.product.ProductChanged;
import com.yuanyuan.search.application.ProductIndexer;
import com.yuanyuan.search.infrastructure.ItemIndexStore;
import io.micrometer.core.instrument.MeterRegistry;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.Instant;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.modulith.events.IncompleteEventPublications;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistrar;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.mysql.MySQLContainer;

/**
 * 磁盘水位时的索引写入（变更 iteration-5 #304）：真实 OpenSearch 上设写入块，索引写入 403 → 计数 + 事件保持未完成；
 * 解除后补投追平。容器与其他测试类共用，开始与结束都清掉本类的索引。
 */
@SpringBootTest(properties = {"spring.flyway.enabled=true", "management.server.port=0"})
@ActiveProfiles({"web", "test"})
@Import(SearchWriteBlockedIntegrationTest.Infra.class)
class SearchWriteBlockedIntegrationTest {

    @TestConfiguration(proxyBeanMethods = false)
    static class Infra {
        @Bean
        @ServiceConnection
        MySQLContainer mysql() {
            return new MySQLContainer("mysql:8.4").withDatabaseName("shop");
        }

        @Bean
        @ServiceConnection(name = "redis")
        GenericContainer<?> redis() {
            return new GenericContainer<>("redis:7.4-alpine")
                    .withCommand("redis-server", "--notify-keyspace-events", "Egx")
                    .withExposedPorts(6379);
        }

        @Bean
        static DynamicPropertyRegistrar opensearch() {
            return OpenSearchTestContainer.registrar();
        }
    }

    @Autowired
    ProductIndexer indexer;

    @Autowired
    ItemIndexStore store;

    @Autowired
    MeterRegistry meters;

    @Autowired
    ApplicationEventPublisher publisher;

    @Autowired
    TransactionTemplate tx;

    @Autowired
    IncompleteEventPublications incomplete;

    @Autowired
    JdbcClient jdbc;

    final HttpClient http = HttpClient.newHttpClient();

    int send(String method, String path, String body) throws Exception {
        HttpRequest.Builder b = HttpRequest.newBuilder(URI.create(OpenSearchTestContainer.url() + path))
                .header("Content-Type", "application/json");
        b.method(
                method, body == null ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofString(body));
        return http.send(b.build(), HttpResponse.BodyHandlers.ofString()).statusCode();
    }

    void block(boolean on) throws Exception {
        assertThat(send("PUT", "/item_v*/_settings", "{\"index.blocks.read_only\":" + (on ? "true" : "null") + "}"))
                .isEqualTo(200);
    }

    @BeforeEach
    void clean() throws Exception {
        send("DELETE", "/item_v*", null);
        indexer.reindex(990000L);
    }

    @AfterEach
    void unblock() throws Exception {
        send("PUT", "/item_v*/_settings", "{\"index.blocks.read_only\":null}");
        send("DELETE", "/item_v*", null);
    }

    double failed() {
        return meters.get("shop.search.index.write.failed")
                .tag("op", "incremental")
                .counter()
                .count();
    }

    long incompleteSearchEvents() {
        return jdbc.sql("""
                        SELECT COUNT(*) FROM EVENT_PUBLICATION
                         WHERE completion_date IS NULL AND listener_id LIKE '%SearchIndexListener%'""").query(Long.class).single();
    }

    @Test
    void blockedWriteIsCountedAndVisibleToTheProbeThenRecovers() throws Exception {
        indexer.reindex(990001L);
        assertThat(store.writeBlocked()).isZero();
        assertThat(store.diskUsedPercent()).isBetween(0, 100);

        block(true);
        assertThat(store.writeBlocked()).isEqualTo(1);
        double before = failed();
        assertThatThrownBy(() -> indexer.reindex(990001L))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("cluster_block_exception");
        assertThat(failed()).isEqualTo(before + 1);

        block(false);
        indexer.reindex(990001L);
        assertThat(store.writeBlocked()).isZero();
    }

    @Test
    void eventStaysIncompleteWhileBlockedAndCatchesUpAfterwards() throws Exception {
        block(true);
        tx.executeWithoutResult(st -> publisher.publishEvent(new ProductChanged(
                DomainEvent.newEventId(), "990002", Instant.now(), 990002L, 1L, ProductChangeType.EDITED, 1)));
        await().during(Duration.ofSeconds(2))
                .atMost(Duration.ofSeconds(30))
                .untilAsserted(() -> assertThat(incompleteSearchEvents()).isEqualTo(1));

        block(false);
        incomplete.resubmitIncompletePublicationsOlderThan(Duration.ZERO);
        await().atMost(Duration.ofSeconds(30))
                .untilAsserted(() -> assertThat(incompleteSearchEvents()).isZero());
    }
}
