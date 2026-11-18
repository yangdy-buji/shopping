package com.yuanyuan.spi.logistics;

import static org.assertj.core.api.Assertions.assertThat;

import com.yuanyuan.channel.logistics.api.ChannelLogisticsApi;
import com.yuanyuan.channel.logistics.api.ChannelLogisticsApi.CreateShipmentCommand;
import com.yuanyuan.channel.logistics.api.ChannelLogisticsApi.CreateShipmentResult;
import com.yuanyuan.spi.runtime.SpiInvoker;
import com.yuanyuan.spi.runtime.plugin.PackageStatus;
import io.micrometer.core.instrument.MeterRegistry;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.Base64;
import java.util.HexFormat;
import java.util.UUID;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.junit.jupiter.api.MethodOrderer;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.TestMethodOrder;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Bean;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.images.builder.ImageFromDockerfile;
import org.testcontainers.mysql.MySQLContainer;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * 物流迁成接入包后的整条链路（平台 SPI 计划 M3 验收）：MySQL + Redis + easypost-mock（从 deploy/docker/easypost-mock 构建），接入包
 * {@code logistics-easypost} 从正式产物 zip 解压的包目录（{@code target/payment-plugins}）加载，经运行时调用。
 *
 * <ul>
 *   <li>包从 zip 加载、ACTIVE；熔断 {@code easypost} 启动即注册（告警指标连续）
 *   <li>迁移前买到、写回前中断的面单：外呼登记里只有 CREATED 与运单号，经包重试时先查已购拿回同一张面单，不再购买（再买会被 easypost-mock 拒为
 *       SHIPMENT.POSTAGE.EXISTS）——迁移前后幂等语义一致（卡里的 legacyBoughtThenSpiFindsPurchased，没有旧实现，用迁移前格式的登记行代替）
 *   <li>同一个签名事件打到旧路径 {@code /webhooks/logistics/easypost} 与新路径 {@code /webhooks/logistics/easypost/easypost-main}：收件箱去重为 1 行；
 *       不存在的连接、错签名一律 400
 * </ul>
 */
@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {"spring.flyway.enabled=true", "management.server.port=0"})
@ActiveProfiles({"web", "test"})
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class LogisticsEasyPostIntegrationTest {

    static final String WEBHOOK_SECRET = "easypost_whsec_test_local_only";

    @SuppressWarnings("resource")
    static final GenericContainer<?> MOCK = new GenericContainer<>(new ImageFromDockerfile(
                            "shop-easypost-mock-it", false)
                    .withFileFromPath(
                            ".", Path.of("../deploy/docker/easypost-mock").toAbsolutePath()))
            .withExposedPorts(12112)
            .waitingFor(Wait.forHttp("/_mock/health"));

    static String mockBase() {
        return "http://" + MOCK.getHost() + ":" + MOCK.getMappedPort(12112);
    }

    @DynamicPropertySource
    static void easypost(DynamicPropertyRegistry r) {
        MOCK.start();
        r.add("shop.channel.easypost.base-url", LogisticsEasyPostIntegrationTest::mockBase);
    }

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
    }

    @LocalServerPort
    int port;

    @Autowired
    SpiInvoker spi;

    @Autowired
    MeterRegistry meters;

    @Autowired
    ChannelLogisticsApi logistics;

    @Autowired
    JdbcClient jdbc;

    final HttpClient http =
            HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).build();
    final JsonMapper json = JsonMapper.builder().build();

    @Test
    @Order(1)
    void packageIsLoadedFromItsZipAndTheBreakerIsRegisteredUpFront() {
        assertThat(spi.packages())
                .filteredOn(p -> p.code().equals("logistics-easypost"))
                .singleElement()
                .satisfies(p -> {
                    assertThat(p.state()).isEqualTo(PackageStatus.State.ACTIVE);
                    assertThat(p.providers()).anySatisfy(s -> assertThat(s).endsWith(":easypost"));
                });
        assertThat(meters.get("shop.channel.breaker.state")
                        .tag("channel", "easypost")
                        .gauge()
                        .value())
                .isZero();
    }

    @Test
    @Order(2)
    void labelBoughtBeforeTheWriteBackIsFoundInsteadOfBoughtAgain() throws Exception {
        // 「迁移前」的购买：直接对模拟服务建 Shipment 并买下，但外呼登记停在 CREATED（写回前进程中断）
        JsonNode shipment = call("POST", "/v2/shipments", """
                {"shipment":{"to_address":{"name":"Jane Doe","street1":"1 Main St","city":"Austin","state":"TX","zip":"78701","country":"US"},
                 "from_address":{"name":"Shipping Dept","street1":"7901 Oakport St","city":"Oakland","state":"CA","zip":"94621","country":"US"},
                 "parcel":{"weight":20},"is_return":false,"options":{"label_format":"PDF","label_size":"4x6"}}}
                """);
        String shipmentId = shipment.path("id").asString();
        String rateId = shipment.path("rates").get(0).path("id").asString();
        JsonNode bought =
                call("POST", "/v2/shipments/" + shipmentId + "/buy", "{\"rate\":{\"id\":\"" + rateId + "\"}}");
        String trackingNo = bought.path("tracking_code").asString();
        String key = "M3-" + UUID.randomUUID();
        LocalDateTime now = LocalDateTime.now(ZoneOffset.UTC);
        jdbc.sql("""
                        INSERT INTO logistics_outbound_call (id, provider, operation, idempotency_key, reference,
                        provider_shipment_id, status, created_at, updated_at)
                        VALUES (?, 'easypost', 'CREATE_SHIPMENT', ?, 'PKG-M3', ?, 'CREATED', ?, ?)
                        """).params(System.nanoTime(), key, shipmentId, now, now).update();

        CreateShipmentResult r = logistics.createShipment(
                "easypost", new CreateShipmentCommand(key, null, shipmentId + "|" + rateId, "PDF", "PKG-M3"));
        assertThat(r.providerShipmentId()).isEqualTo(shipmentId);
        assertThat(r.trackingNo()).isEqualTo(trackingNo);
        assertThat(jdbc.sql("SELECT status FROM logistics_outbound_call WHERE idempotency_key = ?")
                        .param(key)
                        .query(String.class)
                        .single())
                .isEqualTo("SUCCEEDED");
        // 再来一次：登记已是 SUCCEEDED，直接返回，不访问渠道
        assertThat(logistics
                        .createShipment(
                                "easypost",
                                new CreateShipmentCommand(key, null, shipmentId + "|" + rateId, "PDF", "PKG-M3"))
                        .trackingNo())
                .isEqualTo(trackingNo);
    }

    @Test
    @Order(3)
    void webhookOldAndNewPathDeduplicateToOneInboxRow() throws Exception {
        String eventId = "evt_m3_" + UUID.randomUUID().toString().substring(0, 8);
        String body = "{\"id\":\"" + eventId
                + "\",\"object\":\"Event\",\"mode\":\"test\",\"description\":\"batch.created\"," + "\"result\":{}}";
        HttpResponse<String> old = webhook("/webhooks/logistics/easypost", body, sign(WEBHOOK_SECRET, body));
        assertThat(old.statusCode()).as(old.body()).isEqualTo(200);
        HttpResponse<String> fresh =
                webhook("/webhooks/logistics/easypost/easypost-main", body, sign(WEBHOOK_SECRET, body));
        assertThat(fresh.statusCode()).as(fresh.body()).isEqualTo(200);
        assertThat(fresh.body()).contains("DUPLICATE");
        assertThat(jdbc.sql("SELECT COUNT(*) FROM logistics_webhook_inbox WHERE provider_event_id = ?")
                        .param(eventId)
                        .query(Long.class)
                        .single())
                .isEqualTo(1L);

        HttpResponse<String> unknown =
                webhook("/webhooks/logistics/easypost/no-such-conn", body, sign(WEBHOOK_SECRET, body));
        assertThat(unknown.statusCode()).isEqualTo(400);
        assertThat(unknown.body()).contains("CHANNEL_LOGISTICS_WEBHOOK_SIGNATURE_INVALID");
        HttpResponse<String> forged = webhook("/webhooks/logistics/easypost/easypost-main", body, sign("wrong", body));
        assertThat(forged.statusCode()).isEqualTo(400);
    }

    private JsonNode call(String method, String path, String body) throws Exception {
        HttpRequest req = HttpRequest.newBuilder(URI.create(mockBase() + path))
                .header("Authorization", "Basic " + Base64.getEncoder().encodeToString("mock_easypost_key:".getBytes()))
                .header("Content-Type", "application/json")
                .method(method, HttpRequest.BodyPublishers.ofString(body))
                .build();
        HttpResponse<String> res = http.send(req, HttpResponse.BodyHandlers.ofString());
        assertThat(res.statusCode()).as(res.body()).isBetween(200, 299);
        return json.readTree(res.body());
    }

    private HttpResponse<String> webhook(String path, String body, String signature) throws Exception {
        return http.send(
                HttpRequest.newBuilder(URI.create("http://localhost:" + port + path))
                        .header("Content-Type", "application/json")
                        .header("X-Hmac-Signature", signature)
                        .POST(HttpRequest.BodyPublishers.ofString(body))
                        .build(),
                HttpResponse.BodyHandlers.ofString());
    }

    static String sign(String secret, String body) throws Exception {
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
        return "hmac-sha256-hex=" + HexFormat.of().formatHex(mac.doFinal(body.getBytes(StandardCharsets.UTF_8)));
    }
}
