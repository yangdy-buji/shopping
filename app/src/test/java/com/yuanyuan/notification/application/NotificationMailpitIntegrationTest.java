package com.yuanyuan.notification.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuanyuan.SharedContainers;
import com.yuanyuan.SharedMySql;
import com.yuanyuan.common.DomainEvent;
import com.yuanyuan.common.Money;
import com.yuanyuan.events.aftersale.AftersaleChoiceRequired;
import com.yuanyuan.events.cs.CaseSlaEscalated;
import com.yuanyuan.events.fulfillment.TrackingNotActivated;
import com.yuanyuan.events.payment.PaymentActionRequired;
import com.yuanyuan.events.payment.RefundFailed;
import com.yuanyuan.events.product.ProductSubmissionReviewed;
import com.yuanyuan.events.promotion.CouponExpiring;
import com.yuanyuan.events.user.UserRegistered;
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
import org.springframework.boot.data.redis.autoconfigure.DataRedisConnectionDetails;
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

    static final GenericContainer<?> MAILPIT = SharedContainers.mailpit();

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
            return SharedMySql.database();
        }

        @Bean
        DataRedisConnectionDetails redis() {
            return SharedContainers.redis();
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
                Instant.now(),
                "self.vsmall.2c")));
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
                "P1",
                "self.vsmall.2c")));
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

    /** 变更 iteration-5 #484：注册（含社交登录，同一事件）→ 欢迎邮件；重投同一账号只发一封；没有促销内容。 */
    @Test
    void welcomeMailOncePerAccountWithoutPromotion() throws Exception {
        for (int i = 0; i < 2; i++) {
            tx.executeWithoutResult(st -> publisher.publishEvent(new UserRegistered(
                    DomainEvent.newEventId(), "U" + buyerId, Instant.now(), buyerId, "GOOGLE", false, null)));
        }
        JsonNode m = awaitMail("Your account is ready");
        assertRendered(m, "/account", "/help");
        String text = m.path("Text").asText().toLowerCase(java.util.Locale.ROOT);
        assertThat(text).doesNotContain("% off", "coupon", "sale", "unsubscribe");
        Thread.sleep(1_000);
        assertThat(search(email).path("messages")).hasSize(1);
    }

    private void expiring(long couponId, String name) {
        tx.executeWithoutResult(st -> publisher.publishEvent(new CouponExpiring(
                DomainEvent.newEventId(),
                "C" + couponId,
                Instant.now(),
                couponId,
                buyerId,
                name,
                Instant.parse("2026-11-08T12:00:00Z"),
                null,
                null)));
    }

    /** 变更 iteration-5 #485：COUPON_NOTICE 邮件有营销同意才发，带退订页脚与一键退订头。 */
    @Test
    void couponNoticeMailNeedsMarketingConsentAndCarriesUnsubscribe() throws Exception {
        jdbc.sql("INSERT INTO notification_preference (recipient_type, recipient_id, category, channel, opted_in,"
                        + " updated_at) VALUES ('BUYER', ?, 'MARKETING', 'EMAIL', 1, UTC_TIMESTAMP(3))")
                .param(buyerId)
                .update();
        expiring(buyerId, "Fall deal");
        JsonNode m = awaitMail("Your coupon expires soon");
        assertRendered(m, "Fall deal", "Nov 8, 2026", "/account/coupons", "Unsubscribe", "Sheridan");
        JsonNode headers = get("/api/v1/message/" + m.path("ID").asText() + "/headers");
        assertThat(headers.path("List-Unsubscribe-Post").get(0).asText()).isEqualTo("List-Unsubscribe=One-Click");
        assertThat(headers.path("List-Unsubscribe").get(0).asText()).contains("/notifications/unsubscribe?token=");
    }

    @Test
    void couponNoticeMailIsSuppressedWithoutConsentButInboxStillArrives() throws Exception {
        long coupon = buyerId + 1;
        expiring(coupon, "No consent");
        await().atMost(Duration.ofSeconds(30))
                .pollInterval(Duration.ofMillis(500))
                .untilAsserted(() -> assertThat(jdbc.sql("SELECT status FROM notification_send_log WHERE event_id = ?")
                                .param("COUPON_NOTICE:" + coupon)
                                .query(String.class)
                                .list())
                        .containsExactly("SUPPRESSED"));
        assertThat(search(email).path("messages")).isEmpty();
        await().atMost(Duration.ofSeconds(30))
                .pollInterval(Duration.ofMillis(500))
                .untilAsserted(() -> assertThat(jdbc.sql("SELECT status FROM notification_send_log WHERE event_id = ?")
                                .param("INBOX:COUPON_NOTICE:" + coupon)
                                .query(String.class)
                                .list())
                        .containsExactly("SENT"));
    }

    private JsonNode awaitOpsMail(String subjectPart) {
        return await().atMost(Duration.ofSeconds(30))
                .pollInterval(Duration.ofMillis(500))
                .until(
                        () -> {
                            for (JsonNode hit :
                                    search("ops-alerts@example.test").path("messages")) {
                                if (hit.path("Subject").asText().contains(subjectPart)) {
                                    return get(
                                            "/api/v1/message/" + hit.path("ID").asText());
                                }
                            }
                            return null;
                        },
                        x -> x != null);
    }

    /** 变更 iteration-5 #486：退款失败发运营邮箱，只有单号、金额与失败码。 */
    @Test
    void refundFailedMailGoesToOps() throws Exception {
        String refundNo = "RF" + buyerId;
        tx.executeWithoutResult(st -> publisher.publishEvent(new RefundFailed(
                DomainEvent.newEventId(),
                "AS" + buyerId,
                Instant.now(),
                refundNo,
                "AFTERSALE",
                "PAY" + buyerId,
                "P" + buyerId,
                Money.usd(new java.math.BigDecimal("12.50")),
                "card_closed",
                true,
                "self.vsmall.2c")));
        JsonNode m = awaitOpsMail(refundNo);
        assertThat(m.path("To").get(0).path("Address").asText()).isEqualTo("ops-alerts@example.test");
        String blob = m.path("Subject").asText() + m.path("Text").asText();
        assertThat(blob)
                .contains(
                        refundNo,
                        "P" + buyerId,
                        "12.50",
                        "card_closed",
                        "refund offline",
                        "/payment/ops?status=FAILED&keyword=" + refundNo)
                .doesNotContain("{{");
    }

    /** 变更 iteration-5 #487：发品协议提交的审核结果发运营邮箱；后台自建的提交不发。 */
    @Test
    void submissionReviewedMailOnlyForListingProtocolSubmissions() throws Exception {
        long withTask = buyerId;
        long console = buyerId + 1;
        tx.executeWithoutResult(st -> {
            publisher.publishEvent(new ProductSubmissionReviewed(
                    DomainEvent.newEventId(), "x", Instant.now(), console, 1L, true, 11L, null, null));
            publisher.publishEvent(new ProductSubmissionReviewed(
                    DomainEvent.newEventId(), "y", Instant.now(), withTask, 1L, false, null, 3L, null));
        });
        JsonNode m = awaitOpsMail("Product submission " + withTask);
        String blob = m.path("Subject").asText() + m.path("Text").asText();
        assertThat(blob)
                .contains("rejected", "Listing task: 3", "/listing/submissions")
                .doesNotContain("{{");
        for (JsonNode hit : search("ops-alerts@example.test").path("messages")) {
            assertThat(hit.path("Subject").asText()).doesNotContain("Product submission " + console);
        }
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
                Instant.now(),
                "self.vsmall.2c")));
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
                Instant.parse("2026-11-08T12:00:00Z"),
                "self.vsmall.2c")));
        JsonNode m = awaitMail("appears to be lost");
        assertRendered(m, order, "/returns/" + aftersale, "choose a refund or a free replacement");
    }

    @Test
    void paymentActionRequiredMail() throws Exception {
        String parent = "P" + buyerId;
        tx.executeWithoutResult(st -> publisher.publishEvent(new PaymentActionRequired(
                DomainEvent.newEventId(),
                parent,
                Instant.now(),
                "PAY" + buyerId,
                parent,
                "TXN" + buyerId,
                buyerId,
                "self.vsmall.2c")));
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
