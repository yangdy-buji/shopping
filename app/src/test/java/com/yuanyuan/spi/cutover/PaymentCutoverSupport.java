package com.yuanyuan.spi.cutover;

import com.yuanyuan.channel.payment.api.ChannelPaymentApi;
import com.yuanyuan.channel.payment.api.PaymentWebhookApi;
import com.yuanyuan.config.application.DbFeatureFlags;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Path;
import org.junit.jupiter.api.TestInstance;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.images.builder.ImageFromDockerfile;
import org.testcontainers.mysql.MySQLContainer;

/**
 * 支付新旧实现的对比与切换测试的公共装配（平台 SPI 计划 M5）：stripe-mock 与 paypal-mock 容器前各放一个 {@link RecordingProxy}，两套实现都经代理访问
 * （同一 base-url、同一密钥：旧实现读 shop.channel.*，接入包的连接经同一属性取值）。接入包从 app 的 target/payment-plugins 加载（正式产物 zip 解压，
 * 不在测试 classpath 上），所以这里也是「从 zip 加载」的集成用例：漏列 privateArtifacts 时调用会失败。
 *
 * <p>开关 {@code spi.cutover.payment} 写 feature_flag 表后调 {@link DbFeatureFlags#invalidate()} 立即生效。三个子类同一配置，共用一个上下文。
 */
@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {
            "spring.flyway.enabled=true",
            "management.server.port=0",
            // 熔断用例：至少 4 次才计算、打开 1 秒（新旧两套按 shop.channel.breaker.<渠道>.* 读同一组配置）
            "shop.channel.breaker.stripe.minimum-calls=4",
            "shop.channel.breaker.stripe.open-wait=PT1S"
        })
@ActiveProfiles({"web", "test"})
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@Import(PaymentCutoverSupport.Infra.class)
abstract class PaymentCutoverSupport {

    static final String WEBHOOK_ID = "WH-IT-CUTOVER-0001";

    static final RecordingProxy STRIPE = new RecordingProxy();
    static final RecordingProxy PAYPAL = new RecordingProxy();

    @SuppressWarnings("resource")
    static final GenericContainer<?> STRIPE_MOCK =
            new GenericContainer<>("stripe/stripe-mock:v0.206.0").withExposedPorts(12111);

    @SuppressWarnings("resource")
    static final GenericContainer<?> PAYPAL_MOCK = new GenericContainer<>(
                    new ImageFromDockerfile("shop-paypal-mock-it", false)
                            .withFileFromPath(
                                    ".", Path.of("../deploy/docker/paypal-mock").toAbsolutePath()))
            .withEnv("PAYPAL_MOCK_CLIENT_ID", "cut-client")
            .withEnv("PAYPAL_MOCK_CLIENT_SECRET", "cut-secret")
            .withEnv("PAYPAL_MOCK_WEBHOOK_ID", WEBHOOK_ID)
            .withExposedPorts(12113)
            .waitingFor(Wait.forHttp("/_mock/health").forPort(12113));

    @DynamicPropertySource
    static void channels(DynamicPropertyRegistry r) {
        if (!STRIPE_MOCK.isRunning()) {
            STRIPE_MOCK.start();
        }
        if (!PAYPAL_MOCK.isRunning()) {
            PAYPAL_MOCK.start();
        }
        STRIPE.target = "http://" + STRIPE_MOCK.getHost() + ":" + STRIPE_MOCK.getMappedPort(12111);
        PAYPAL.target = paypalMock();
        r.add("shop.channel.stripe.base-url", STRIPE::url);
        r.add("shop.channel.stripe.api-key", () -> "sk_test_123");
        r.add("shop.channel.paypal.base-url", PAYPAL::url);
        r.add("shop.channel.paypal.client-id", () -> "cut-client");
        r.add("shop.channel.paypal.client-secret", () -> "cut-secret");
        r.add("shop.channel.paypal.webhook-id", () -> WEBHOOK_ID);
    }

    static String paypalMock() {
        return "http://" + PAYPAL_MOCK.getHost() + ":" + PAYPAL_MOCK.getMappedPort(12113);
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

    @Autowired
    @Qualifier("channelPaymentService")
    ChannelPaymentApi channels;

    @Autowired
    PaymentWebhookApi webhooks;

    @Autowired
    JdbcClient jdbc;

    @Autowired
    DbFeatureFlags flags;

    /** 开关：true 走接入包，false 走旧实现。立即生效。 */
    void useSpi(boolean on) {
        jdbc.sql("""
                        INSERT INTO feature_flag (flag_key, enabled, rules, description, version, updated_by, created_at, updated_at)
                        VALUES ('spi.cutover.payment', :on, NULL, 'test', 0, 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3))
                        ON DUPLICATE KEY UPDATE enabled = :on, version = version + 1, updated_at = UTC_TIMESTAMP(3)
                        """).param("on", on ? 1 : 0).update();
        flags.invalidate();
    }

    static String mockPost(String path) throws Exception {
        HttpResponse<String> res = HttpClient.newHttpClient()
                .send(
                        HttpRequest.newBuilder(URI.create(paypalMock() + path))
                                .POST(HttpRequest.BodyPublishers.noBody())
                                .build(),
                        HttpResponse.BodyHandlers.ofString());
        if (res.statusCode() >= 300) {
            throw new IllegalStateException(path + " -> " + res.statusCode() + " " + res.body());
        }
        return res.body();
    }

    static String mockGet(String path) throws Exception {
        return HttpClient.newHttpClient()
                .send(
                        HttpRequest.newBuilder(URI.create(paypalMock() + path)).build(),
                        HttpResponse.BodyHandlers.ofString())
                .body();
    }
}
