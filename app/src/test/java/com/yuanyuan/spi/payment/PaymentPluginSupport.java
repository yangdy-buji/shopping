package com.yuanyuan.spi.payment;

import com.yuanyuan.SharedContainers;
import com.yuanyuan.SharedMySql;
import com.yuanyuan.channel.payment.api.ChannelPaymentApi;
import com.yuanyuan.channel.payment.api.PaymentWebhookApi;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Path;
import org.junit.jupiter.api.TestInstance;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.data.redis.autoconfigure.DataRedisConnectionDetails;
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
 * 支付接入包集成测试的公共装配（平台 SPI 计划 M5，MC 起只有接入包一条路径）：stripe-mock 与 paypal-mock 容器前各放一个 {@link RecordingProxy}，
 * 接入包的连接（{@code stripe-vsmall}、{@code paypal-vsmall}）经 shop.channel.* 同一属性取 base-url 与密钥，经代理访问。接入包从 app 的
 * target/payment-plugins 加载（正式产物 zip 解压，不在测试 classpath 上），所以这里也是「从 zip 加载」的集成用例：漏列 privateArtifacts 时调用会失败。
 */
@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {
            "spring.flyway.enabled=true",
            "management.server.port=0",
            // 熔断用例：至少 4 次才计算、打开 1 秒（运行时熔断按 shop.channel.breaker.<渠道>.* 读配置）
            "shop.channel.breaker.stripe.minimum-calls=4",
            "shop.channel.breaker.stripe.open-wait=PT1S"
        })
@ActiveProfiles({"web", "test"})
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@Import(PaymentPluginSupport.Infra.class)
abstract class PaymentPluginSupport {

    static final String WEBHOOK_ID = "WH-IT-CUTOVER-0001";

    static final RecordingProxy STRIPE = new RecordingProxy();
    static final RecordingProxy PAYPAL = new RecordingProxy();

    @SuppressWarnings("resource")
    static final GenericContainer<?> STRIPE_MOCK = SharedContainers.stripeMock();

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
            return SharedMySql.database();
        }

        @Bean
        DataRedisConnectionDetails redis() {
            return SharedContainers.redis();
        }
    }

    @Autowired
    @Qualifier("channelPaymentService")
    ChannelPaymentApi channels;

    @Autowired
    PaymentWebhookApi webhooks;

    @Autowired
    JdbcClient jdbc;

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
