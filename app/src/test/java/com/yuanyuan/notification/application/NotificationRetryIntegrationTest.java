package com.yuanyuan.notification.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.yuanyuan.common.DomainEvent;
import com.yuanyuan.common.Money;
import com.yuanyuan.common.job.JobHeartbeat;
import com.yuanyuan.events.payment.DisputeOpened;
import com.yuanyuan.notification.api.NotificationSendApi;
import io.micrometer.core.instrument.MeterRegistry;
import java.io.IOException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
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
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.mysql.MySQLContainer;

/**
 * SMTP 瞬时失败重投（变更 iteration-5 #302，取代 #291）：真实 JavaMail 对脚本化 SMTP，真实事件发布登记补投。
 * 事件用 DisputeOpened → 运营邮件 DISPUTE_OPENED（收件人是配置的运营邮箱，不依赖买家数据）。
 */
@SpringBootTest(
        properties = {
            "spring.flyway.enabled=true",
            "management.server.port=0",
            "shop.notification.ops-email=ops@example.test",
            "spring.mail.properties.mail.smtp.connectiontimeout=1000",
            "spring.mail.properties.mail.smtp.timeout=2000"
        })
@ActiveProfiles({"web", "test"})
@Import(NotificationRetryIntegrationTest.Infra.class)
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class NotificationRetryIntegrationTest {

    static final ScriptedSmtpServer SMTP;

    static {
        try {
            SMTP = new ScriptedSmtpServer();
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    @DynamicPropertySource
    static void mail(DynamicPropertyRegistry r) {
        r.add("spring.mail.host", () -> "127.0.0.1");
        r.add("spring.mail.port", () -> SMTP.port);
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
    JdbcClient jdbc;

    @Autowired
    ApplicationEventPublisher publisher;

    @Autowired
    TransactionTemplate tx;

    @Autowired
    IncompleteEventPublications incomplete;

    @Autowired
    NotificationSendApi sender;

    @Autowired
    MeterRegistry meters;

    @Autowired
    NotificationSendMetrics metrics;

    @Autowired
    JobHeartbeat heartbeat;

    @Autowired
    Clock clock;

    @AfterAll
    void shutdown() throws IOException {
        SMTP.stop();
    }

    @BeforeEach
    void reset() {
        SMTP.respondNormally();
        SMTP.accepted.set(0);
    }

    String publish() {
        String disputeNo = "DP" + UUID.randomUUID().toString().substring(0, 12);
        tx.executeWithoutResult(st -> publisher.publishEvent(new DisputeOpened(
                DomainEvent.newEventId(),
                disputeNo,
                Instant.now(),
                disputeNo,
                "PAY1",
                "PO1",
                "TXN1",
                Money.usd("10.00"),
                "fraudulent",
                Instant.now().plus(Duration.ofDays(7)))));
        return "DISPUTE_OPENED:" + disputeNo;
    }

    Map<String, Object> row(String requestId) {
        return jdbc.sql("SELECT status, retry_count, error_code FROM notification_send_log WHERE event_id = ?")
                .param(requestId)
                .query()
                .singleRow();
    }

    boolean exists(String requestId) {
        return jdbc.sql("SELECT COUNT(*) FROM notification_send_log WHERE event_id = ?")
                        .param(requestId)
                        .query(Long.class)
                        .single()
                > 0;
    }

    long incompleteFor(String requestId) {
        String disputeNo = requestId.substring(requestId.indexOf(':') + 1);
        return jdbc.sql("""
                        SELECT COUNT(*) FROM EVENT_PUBLICATION
                         WHERE completion_date IS NULL AND listener_id LIKE '%DisputeMailListener%'
                           AND serialized_event LIKE ?""").param("%" + disputeNo + "%").query(Long.class).single();
    }

    /** 发出并等到第一次尝试失败：PENDING 且事件未完成。 */
    String publishAndAwaitFirstFailure() {
        String requestId = publish();
        await().atMost(Duration.ofSeconds(30)).until(() -> exists(requestId));
        await().atMost(Duration.ofSeconds(30)).untilAsserted(() -> {
            assertThat(row(requestId).get("status")).isEqualTo("PENDING");
            assertThat(failedPublications(requestId)).isEqualTo(1);
        });
        return requestId;
    }

    /** 监听器异常结束后 Modulith 会把状态记成 FAILED / 保持未完成；两种都算没完成。这里只看 completion_date。 */
    long failedPublications(String requestId) {
        return incompleteFor(requestId);
    }

    void makeDue(String requestId) {
        jdbc.sql("UPDATE notification_send_log SET updated_at = DATE_SUB(UTC_TIMESTAMP(3), INTERVAL 2 HOUR)"
                        + " WHERE event_id = ?")
                .param(requestId)
                .update();
    }

    void resubmit() {
        incomplete.resubmitIncompletePublicationsOlderThan(Duration.ZERO);
    }

    double failedCount(String reason) {
        return meters.get("shop.notification.send.failed")
                .tag("reason", reason)
                .counter()
                .count();
    }

    @Test
    void fourHundredAtDataIsRetriedAndDeliveredExactlyOnce() {
        SMTP.dataEnd = 454; // SES 限流
        String requestId = publishAndAwaitFirstFailure();
        assertThat(SMTP.accepted.get()).isZero();

        // 没到期：这轮补投不发、事件不能被标记完成（回归：修复前第二轮补投会让事件静默完成）
        resubmit();
        await().during(Duration.ofSeconds(2)).atMost(Duration.ofSeconds(10)).untilAsserted(() -> {
            assertThat(failedPublications(requestId)).isEqualTo(1);
            assertThat(row(requestId).get("retry_count")).isEqualTo(0);
        });

        // 到期但渠道仍失败：计一次尝试，继续未完成
        makeDue(requestId);
        resubmit();
        await().atMost(Duration.ofSeconds(30))
                .untilAsserted(
                        () -> assertThat(row(requestId).get("retry_count")).isEqualTo(1));
        await().atMost(Duration.ofSeconds(10))
                .untilAsserted(() -> assertThat(failedPublications(requestId)).isEqualTo(1));

        // 渠道恢复：发出一封，事件完成
        SMTP.respondNormally();
        makeDue(requestId);
        resubmit();
        await().atMost(Duration.ofSeconds(30))
                .untilAsserted(() -> assertThat(row(requestId).get("status")).isEqualTo("SENT"));
        await().atMost(Duration.ofSeconds(30))
                .untilAsserted(() -> assertThat(failedPublications(requestId)).isZero());
        assertThat(row(requestId).get("retry_count")).isEqualTo(2);
        assertThat(SMTP.accepted.get()).isEqualTo(1);

        // 已完成不会再发
        resubmit();
        await().during(Duration.ofSeconds(1))
                .atMost(Duration.ofSeconds(5))
                .untilAsserted(() -> assertThat(SMTP.accepted.get()).isEqualTo(1));
    }

    @Test
    void unreachableServerIsRetriedAfterItComesBack() throws Exception {
        SMTP.stop();
        String requestId;
        try {
            requestId = publishAndAwaitFirstFailure();
        } finally {
            SMTP.start();
        }
        makeDue(requestId);
        resubmit();
        String id = requestId;
        await().atMost(Duration.ofSeconds(30))
                .untilAsserted(() -> assertThat(row(id).get("status")).isEqualTo("SENT"));
        assertThat(SMTP.accepted.get()).isEqualTo(1);
    }

    @Test
    void greetingAndRecipientFourHundredsAreTemporary() {
        SMTP.greeting = 421;
        String greeting = publishAndAwaitFirstFailure();
        assertThat(row(greeting).get("status")).isEqualTo("PENDING");
        SMTP.respondNormally();
        SMTP.rcptTo = 451;
        String rcpt = publishAndAwaitFirstFailure();
        assertThat(row(rcpt).get("status")).isEqualTo("PENDING");
        // 收尾：恢复后都发出，不留给其他用例
        SMTP.respondNormally();
        makeDue(greeting);
        makeDue(rcpt);
        resubmit();
        await().atMost(Duration.ofSeconds(30)).untilAsserted(() -> {
            assertThat(row(greeting).get("status")).isEqualTo("SENT");
            assertThat(row(rcpt).get("status")).isEqualTo("SENT");
        });
    }

    @Test
    void exhaustedRetriesEndAsFailedWithAMetricAndTheEventCompletes() {
        SMTP.dataEnd = 421;
        String requestId = publishAndAwaitFirstFailure();
        double before = failedCount("retry_exhausted");
        jdbc.sql("UPDATE notification_send_log SET retry_count = ? WHERE event_id = ?")
                .param(NotificationSendService.MAX_ATTEMPTS - 1)
                .param(requestId)
                .update();
        makeDue(requestId);
        resubmit();
        await().atMost(Duration.ofSeconds(30))
                .untilAsserted(() -> assertThat(row(requestId).get("status")).isEqualTo("FAILED"));
        assertThat(row(requestId).get("error_code")).isEqualTo(NotificationSendService.RETRY_EXHAUSTED);
        await().atMost(Duration.ofSeconds(30))
                .untilAsserted(() -> assertThat(failedPublications(requestId)).isZero());
        assertThat(failedCount("retry_exhausted")).isEqualTo(before + 1);
    }

    @Test
    void fiveHundredsAreTerminalAtOnceAndTheEventCompletes() {
        SMTP.rcptTo = 550;
        String requestId = publish();
        await().atMost(Duration.ofSeconds(30)).until(() -> exists(requestId));
        await().atMost(Duration.ofSeconds(30))
                .untilAsserted(() -> assertThat(row(requestId).get("status")).isEqualTo("FAILED"));
        assertThat(row(requestId).get("error_code")).isEqualTo("CHANNEL_EMAIL_REJECTED");
        await().atMost(Duration.ofSeconds(30))
                .untilAsserted(() -> assertThat(failedPublications(requestId)).isZero());
        assertThat(SMTP.accepted.get()).isZero();
    }

    @Test
    void syncSendRecordsFailureInsteadOfThrowingAndDoesNotRetry() {
        SMTP.dataEnd = 454;
        double before = failedCount("sync_temporary");
        String requestId = "sync-" + UUID.randomUUID();
        NotificationSendApi.SendResult r = sender.sendNow(new NotificationSendApi.SendNowCommand(
                requestId, "AUTH_OTP", "EMAIL", "BUYER", 7L, "buyer@example.test", Map.of("code", "123456")));
        assertThat(r.status()).isEqualTo("FAILED");
        assertThat(row(requestId).get("error_code")).isEqualTo("CHANNEL_EMAIL_UNAVAILABLE");
        assertThat(failedCount("sync_temporary")).isEqualTo(before + 1);
    }

    @Test
    void stalePendingRowsAreSweptToFailed() {
        String stale = "sweep-stale-" + UUID.randomUUID();
        String fresh = "sweep-fresh-" + UUID.randomUUID();
        for (String id : new String[] {stale, fresh}) {
            jdbc.sql("""
                            INSERT INTO notification_send_log
                              (id, message_no, event_id, template_code, template_version, channel, recipient_type, recipient_id,
                               address_hash, status, provider, provider_msg_id, error_code, retry_count, created_at, updated_at)
                            VALUES (?, ?, ?, 'AUTH_OTP', 1, 'EMAIL', 'BUYER', 7, 'h', 'PENDING', '', '', '', 0,
                                    UTC_TIMESTAMP(3), UTC_TIMESTAMP(3))""")
                    .param(java.util.concurrent.ThreadLocalRandom.current().nextLong(1, Long.MAX_VALUE))
                    .param(NotificationSendService.newMessageNo())
                    .param(id)
                    .update();
        }
        jdbc.sql("UPDATE notification_send_log SET updated_at = DATE_SUB(UTC_TIMESTAMP(3), INTERVAL 7 HOUR)"
                        + " WHERE event_id = ?")
                .param(stale)
                .update();
        new SendLogSweepJob(jdbc, metrics, heartbeat, clock).run();
        assertThat(row(stale).get("status")).isEqualTo("FAILED");
        assertThat(row(stale).get("error_code")).isEqualTo(SendLogSweepJob.STALE_CODE);
        assertThat(row(fresh).get("status")).isEqualTo("PENDING");
    }
}
