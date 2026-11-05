package com.yuanyuan.notification.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuanyuan.common.DomainEvent;
import com.yuanyuan.events.aftersale.AftersaleChoiceRequired;
import com.yuanyuan.events.cs.CaseSlaEscalated;
import com.yuanyuan.events.fulfillment.TrackingNotActivated;
import com.yuanyuan.events.payment.PaymentActionRequired;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;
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
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.mysql.MySQLContainer;

/**
 * dev 上不能真实触发的通知（要快进 120 小时或承诺送达时间）走“事件 → 真实 SMTP → Mailpit”（功能验证 D，变更 iteration-5 #396）：
 * 模板、占位符、收件人、无敏感信息与 scripts/demo/iteration-6/mail-templates.py 同一套核对。
 */
@SpringBootTest(
        properties = {
            "spring.flyway.enabled=true",
            "management.server.port=0",
            "shop.notification.ops-email=ops-alerts@example.test"
        })
@ActiveProfiles({"web", "test"})
@Import(NotificationMailpitIntegrationTest.Infra.class)
class NotificationMailpitIntegrationTest {

    static final GenericContainer<?> MAILPIT =
            new GenericContainer<>("axllent/mailpit:v1.31.6").withExposedPorts(1025, 8025);

    static {
        MAILPIT.start();
    }

    @DynamicPropertySource
    static void mail(DynamicPropertyRegistry r) {
        r.add("spring.mail.host", MAILPIT::getHost);
        r.add("spring.mail.port", () -> MAILPIT.getMappedPort(1025));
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

    private static final ObjectMapper JSON = new ObjectMapper();
    private final HttpClient http = HttpClient.newHttpClient();

    @Autowired
    JdbcClient jdbc;

    @Autowired
    ApplicationEventPublisher publisher;

    @Autowired
    TransactionTemplate tx;

    long buyerId;
    String email;

    @BeforeEach
    void buyer() {
        buyerId = Math.abs(UUID.randomUUID().getMostSignificantBits() >> 12);
        email = "mailpit." + buyerId + "@example.test";
        jdbc.sql("INSERT INTO `user` (id, email, register_source, created_at, updated_at)"
                        + " VALUES (?, ?, 'EMAIL_OTP', UTC_TIMESTAMP(3), UTC_TIMESTAMP(3))")
                .params(buyerId, email)
                .update();
    }

    @Test
    void trackingNotActivatedMail() throws Exception {
        String order = "S" + buyerId;
        String delivery = "D" + buyerId;
        tx.executeWithoutResult(st -> publisher.publishEvent(new TrackingNotActivated(
                DomainEvent.newEventId(),
                delivery,
                Instant.now(),
                order,
                buyerId,
                1L,
                delivery,
                "SUSPECTED_FAKE",
                Instant.now())));
        JsonNode m = awaitMail("no carrier updates");
        assertRendered(m, order, "/orders/" + order + "/not-received");
    }

    /** 功能收尾 E（变更 iteration-5 #412）：工单超时升级 → 运营邮箱，正文只有工单号、级别、角色与后台链接。 */
    @Test
    void caseSlaEscalatedMailGoesToOps() throws Exception {
        String caseNo = "C" + buyerId;
        tx.executeWithoutResult(st -> publisher.publishEvent(new CaseSlaEscalated(
                DomainEvent.newEventId(),
                caseNo,
                Instant.now(),
                caseNo,
                2,
                "CS_MANAGER",
                "FIRST_RESPONSE",
                "GENERAL",
                "P1")));
        JsonNode m = await().atMost(Duration.ofSeconds(30))
                .pollInterval(Duration.ofMillis(500))
                .until(
                        () -> {
                            for (JsonNode hit :
                                    search("ops-alerts@example.test").path("messages")) {
                                if (hit.path("Subject").asText().contains(caseNo)) {
                                    return get(
                                            "/api/v1/message/" + hit.path("ID").asText());
                                }
                            }
                            return null;
                        },
                        x -> x != null);
        assertThat(m.path("To").get(0).path("Address").asText()).isEqualTo("ops-alerts@example.test");
        String blob = m.path("Subject").asText() + m.path("Text").asText();
        assertThat(blob)
                .contains(caseNo, "CS_MANAGER", "first response", "/cs/cases/" + caseNo)
                .doesNotContain("{{");
    }

    @Test
    void remindStageSendsNoBuyerMail() throws Exception {
        String order = "S" + buyerId;
        String delivery = "D" + buyerId;
        tx.executeWithoutResult(st -> publisher.publishEvent(new TrackingNotActivated(
                DomainEvent.newEventId(),
                delivery,
                Instant.now(),
                order,
                buyerId,
                1L,
                delivery,
                "REMIND",
                Instant.now())));
        Thread.sleep(2_000);
        assertThat(search(email).path("messages")).isEmpty();
    }

    @Test
    void packageLostChoiceMail() throws Exception {
        String order = "S" + buyerId;
        String aftersale = "AS" + buyerId;
        tx.executeWithoutResult(st -> publisher.publishEvent(new AftersaleChoiceRequired(
                DomainEvent.newEventId(),
                aftersale,
                Instant.now(),
                aftersale,
                order,
                buyerId,
                "LOST_CHOICE",
                Instant.parse("2026-11-08T12:00:00Z"))));
        JsonNode m = awaitMail("appears to be lost");
        assertRendered(m, order, "/returns/" + aftersale, "choose a refund or a free replacement");
    }

    @Test
    void paymentActionRequiredMail() throws Exception {
        String parent = "P" + buyerId;
        tx.executeWithoutResult(st -> publisher.publishEvent(new PaymentActionRequired(
                DomainEvent.newEventId(), parent, Instant.now(), "PAY" + buyerId, parent, "TXN" + buyerId, buyerId)));
        JsonNode m = awaitMail("Verify your payment");
        assertRendered(m, parent, "/pay?parent=" + parent);
    }

    private void assertRendered(JsonNode m, String... expected) {
        String blob = m.path("Subject").asText()
                + m.path("Text").asText()
                + m.path("HTML").asText();
        assertThat(m.path("To").get(0).path("Address").asText()).isEqualTo(email);
        assertThat(blob).doesNotContain("{{").doesNotContain("null").doesNotContain(email);
        assertThat(m.path("Subject").asText() + m.path("Text").asText()).contains(expected);
    }

    private JsonNode awaitMail(String subject) {
        return await().atMost(Duration.ofSeconds(30))
                .pollInterval(Duration.ofMillis(500))
                .until(() -> find(subject), m -> m != null);
    }

    private JsonNode find(String subject) throws Exception {
        for (JsonNode hit : search(email).path("messages")) {
            if (hit.path("Subject").asText().contains(subject)) {
                return get("/api/v1/message/" + hit.path("ID").asText());
            }
        }
        return null;
    }

    private JsonNode search(String to) throws Exception {
        return get("/api/v1/search?query=" + URLEncoder.encode("to:\"" + to + "\"", StandardCharsets.UTF_8));
    }

    private JsonNode get(String path) throws Exception {
        URI uri = URI.create("http://" + MAILPIT.getHost() + ":" + MAILPIT.getMappedPort(8025) + path);
        HttpResponse<String> r = http.send(HttpRequest.newBuilder(uri).build(), HttpResponse.BodyHandlers.ofString());
        return JSON.readTree(r.body());
    }
}
