package com.yuanyuan.notification.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.yuanyuan.common.DomainEvent;
import com.yuanyuan.common.Money;
import com.yuanyuan.common.job.JobHeartbeat;
import com.yuanyuan.events.payment.DisputeOpened;
import com.yuanyuan.notification.api.NotificationPrivacyApi;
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
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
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
@ExtendWith(OutputCaptureExtension.class)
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
                Instant.now().plus(Duration.ofDays(7)),
                null,
                "self.vsmall.2c")));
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

    // ---------- 同步发送重投（变更 iteration-5 #453） ----------

    @Autowired
    SyncRetryPayloads payloads;

    @Autowired
    NotificationSendService sendService;

    @Autowired
    NotificationPrivacyApi notificationPrivacy;

    static final String ADDRESS = "retry-buyer@example.test";
    static final String SECRET_VAR = "https://example.test/revoke?token=sekret-token-value";

    SyncSendRetryJob job() {
        return new SyncSendRetryJob(payloads, sendService, heartbeat);
    }

    NotificationSendApi.SendNowCommand newDevice(String requestId) {
        return new NotificationSendApi.SendNowCommand(
                requestId,
                "AUTH_NEW_DEVICE",
                "EMAIL",
                "BUYER",
                7L,
                ADDRESS,
                Map.of("device", "Firefox on Mac", "revokeUrl", SECRET_VAR));
    }

    NotificationSendApi.SendNowCommand privacyReceipt(String requestId) {
        return new NotificationSendApi.SendNowCommand(
                requestId,
                "PRIVACY_REQUEST_RECEIVED",
                "EMAIL",
                "BUYER",
                7L,
                ADDRESS,
                Map.of("requestNo", "PR1", "requestType", "access", "dueDate", "Jan 1", "requestsUrl", "https://x"));
    }

    long payloadCount(String requestId) {
        return jdbc.sql("SELECT COUNT(*) FROM notification_retry_payload WHERE event_id = ?")
                .param(requestId)
                .query(Long.class)
                .single();
    }

    void makePayloadDue(String requestId) {
        makeDue(requestId);
        jdbc.sql("UPDATE notification_retry_payload SET next_attempt_at = DATE_SUB(UTC_TIMESTAMP(3), INTERVAL 1 MINUTE)"
                        + " WHERE event_id = ?")
                .param(requestId)
                .update();
    }

    @Test
    void syncSendRetriesAfterTransientFailureExactlyOnceAndClearsThePayload(CapturedOutput output) {
        SMTP.dataEnd = 454;
        String requestId = "new-device-" + UUID.randomUUID();
        NotificationSendApi.SendResult first = sender.sendNow(newDevice(requestId));
        assertThat(first.status()).isEqualTo("PENDING");
        assertThat(SMTP.accepted.get()).isZero();
        assertThat(row(requestId).get("status")).isEqualTo("PENDING");
        assertThat(payloadCount(requestId)).isEqualTo(1);

        // 只有密文：库里没有地址与变量的明文
        byte[] stored = jdbc.sql("SELECT payload_cipher FROM notification_retry_payload WHERE event_id = ?")
                .param(requestId)
                .query(byte[].class)
                .single();
        String asText = new String(stored, java.nio.charset.StandardCharsets.ISO_8859_1);
        assertThat(asText).doesNotContain(ADDRESS).doesNotContain("sekret-token-value");

        // 没到期：任务不发
        job().retryDue();
        assertThat(SMTP.accepted.get()).isZero();

        // 还没恢复：再失败一次，次数加一，载荷还在
        makePayloadDue(requestId);
        job().retryDue();
        assertThat(row(requestId).get("status")).isEqualTo("PENDING");
        assertThat(row(requestId).get("retry_count")).isEqualTo(1);
        assertThat(payloadCount(requestId)).isEqualTo(1);

        // 恢复：恰好 1 封，载荷清除
        SMTP.respondNormally();
        makePayloadDue(requestId);
        job().retryDue();
        assertThat(SMTP.accepted.get()).isEqualTo(1);
        assertThat(row(requestId).get("status")).isEqualTo("SENT");
        assertThat(payloadCount(requestId)).isZero();

        // 再跑、同一请求再调用：不多发
        makeDue(requestId);
        job().retryDue();
        assertThat(sender.sendNow(newDevice(requestId)).status()).isEqualTo("SENT");
        assertThat(SMTP.accepted.get()).isEqualTo(1);
        assertThat(payloadCount(requestId)).isZero();

        // 全程日志没有明文地址与变量
        assertThat(output.getAll())
                .doesNotContain(ADDRESS)
                .doesNotContain("sekret-token-value")
                .doesNotContain("Firefox on Mac");
    }

    @Test
    void syncRetryExhaustedEndsFailedWithMetricAndClearsPayload() {
        SMTP.dataEnd = 454;
        double before = failedCount("retry_exhausted");
        String requestId = "new-device-" + UUID.randomUUID();
        sender.sendNow(newDevice(requestId));
        jdbc.sql("UPDATE notification_send_log SET retry_count = ? WHERE event_id = ?")
                .params(NotificationSendService.MAX_ATTEMPTS - 1, requestId)
                .update();
        makePayloadDue(requestId);
        job().retryDue();
        assertThat(row(requestId).get("status")).isEqualTo("FAILED");
        assertThat(row(requestId).get("error_code")).isEqualTo(NotificationSendService.RETRY_EXHAUSTED);
        assertThat(failedCount("retry_exhausted")).isEqualTo(before + 1);
        assertThat(payloadCount(requestId)).isZero();
    }

    @Test
    void privacyReceiptsRetryFirstAndLongerThanOtherMail() {
        SMTP.dataEnd = 454;
        String normal = "new-device-" + UUID.randomUUID();
        String receipt = "privacy-" + UUID.randomUUID();
        sender.sendNow(newDevice(normal));
        sender.sendNow(privacyReceipt(receipt));
        makePayloadDue(normal);
        makePayloadDue(receipt);
        assertThat(payloads.due(50).stream()
                        .map(SyncRetryPayloads.Stored::eventId)
                        .filter(id -> id.equals(normal) || id.equals(receipt)))
                .containsExactly(receipt, normal);
        // 普通邮件 8 次就放弃的次数，隐私回执还在继续
        jdbc.sql("UPDATE notification_send_log SET retry_count = ? WHERE event_id = ?")
                .params(NotificationSendService.MAX_ATTEMPTS, receipt)
                .update();
        makePayloadDue(receipt);
        job().retryDue();
        assertThat(row(receipt).get("status")).isEqualTo("PENDING");
        assertThat(payloadCount(receipt)).isEqualTo(1);
        jdbc.sql("UPDATE notification_send_log SET retry_count = ? WHERE event_id = ?")
                .params(SyncRetryPayloads.PRIORITY_MAX_ATTEMPTS - 1, receipt)
                .update();
        makePayloadDue(receipt);
        job().retryDue();
        assertThat(row(receipt).get("status")).isEqualTo("FAILED");
        assertThat(payloadCount(receipt)).isZero();
        // 清理本用例留下的普通载荷
        jdbc.sql("DELETE FROM notification_retry_payload WHERE event_id = ?")
                .param(normal)
                .update();
    }

    @Test
    void expiredPayloadEndsFailedWithMetricAndIsDeleted() {
        SMTP.dataEnd = 454;
        double before = failedCount("retry_exhausted");
        String requestId = "new-device-" + UUID.randomUUID();
        sender.sendNow(newDevice(requestId));
        jdbc.sql("UPDATE notification_retry_payload SET expires_at = DATE_SUB(UTC_TIMESTAMP(3), INTERVAL 1 MINUTE)"
                        + " WHERE event_id = ?")
                .param(requestId)
                .update();
        job().expire();
        assertThat(row(requestId).get("status")).isEqualTo("FAILED");
        assertThat(row(requestId).get("error_code")).isEqualTo(NotificationSendService.RETRY_EXPIRED);
        assertThat(failedCount("retry_exhausted")).isEqualTo(before + 1);
        assertThat(payloadCount(requestId)).isZero();
    }

    @Test
    void payloadCommitsWithCallerTransactionAndRollsBackWithIt() {
        String rolledBack = "new-device-" + UUID.randomUUID();
        tx.executeWithoutResult(st -> {
            assertThat(sender.sendNow(newDevice(rolledBack)).status()).isEqualTo("PENDING");
            st.setRollbackOnly();
        });
        assertThat(payloadCount(rolledBack)).isZero();
        assertThat(exists(rolledBack)).isFalse();
        assertThat(SMTP.accepted.get()).isZero();

        // 提交后首发失败：载荷已随事务提交，任务能接上
        SMTP.dataEnd = 454;
        String committed = "new-device-" + UUID.randomUUID();
        tx.executeWithoutResult(st -> sender.sendNow(newDevice(committed)));
        assertThat(row(committed).get("status")).isEqualTo("PENDING");
        assertThat(payloadCount(committed)).isEqualTo(1);
        SMTP.respondNormally();
        makePayloadDue(committed);
        job().retryDue();
        assertThat(SMTP.accepted.get()).isEqualTo(1);
        assertThat(payloadCount(committed)).isZero();
    }

    /** 提交后、首发之前进程退出：只有载荷，没有发送日志。任务发出恰好 1 封。 */
    @Test
    void payloadWithoutSendLogIsDeliveredByTheJob() {
        String requestId = "new-device-" + UUID.randomUUID();
        assertThat(payloads.save(newDevice(requestId))).isTrue();
        assertThat(exists(requestId)).isFalse();
        jdbc.sql("UPDATE notification_retry_payload SET next_attempt_at = DATE_SUB(UTC_TIMESTAMP(3), INTERVAL 1 MINUTE)"
                        + " WHERE event_id = ?")
                .param(requestId)
                .update();
        job().retryDue();
        assertThat(SMTP.accepted.get()).isEqualTo(1);
        assertThat(row(requestId).get("status")).isEqualTo("SENT");
        assertThat(payloadCount(requestId)).isZero();
    }

    @Test
    void permanentRejectionClearsThePayloadAndCodesAreNotRetried() {
        SMTP.dataEnd = 550;
        String rejected = "new-device-" + UUID.randomUUID();
        assertThat(sender.sendNow(newDevice(rejected)).status()).isEqualTo("FAILED");
        assertThat(payloadCount(rejected)).isZero();

        SMTP.dataEnd = 454;
        String otp = "otp-" + UUID.randomUUID();
        assertThat(sender.sendNow(new NotificationSendApi.SendNowCommand(
                                otp, "AUTH_OTP", "EMAIL", "BUYER", 7L, ADDRESS, Map.of("code", "123456")))
                        .status())
                .isEqualTo("FAILED");
        assertThat(payloadCount(otp)).as("验证码不存载荷").isZero();

        // 模板不存在：报错给调用方，不留载荷
        String unknown = "unknown-" + UUID.randomUUID();
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> sender.sendNow(new NotificationSendApi.SendNowCommand(
                        unknown, "NO_SUCH_TEMPLATE", "EMAIL", "BUYER", 7L, ADDRESS, Map.of())))
                .isInstanceOf(com.yuanyuan.common.BizException.class);
        assertThat(payloadCount(unknown)).isZero();
    }

    @Test
    void erasingARecipientDropsPendingMailButKeepsPrivacyReceipts() {
        SMTP.dataEnd = 454;
        long recipient = 880000L + (System.nanoTime() % 1000);
        String normal = "new-device-" + UUID.randomUUID();
        String receipt = "privacy-" + UUID.randomUUID();
        sender.sendNow(new NotificationSendApi.SendNowCommand(
                normal,
                "AUTH_NEW_DEVICE",
                "EMAIL",
                "BUYER",
                recipient,
                ADDRESS,
                Map.of("device", "d", "revokeUrl", "u")));
        sender.sendNow(new NotificationSendApi.SendNowCommand(
                receipt,
                "PRIVACY_REQUEST_RECEIVED",
                "EMAIL",
                "BUYER",
                recipient,
                ADDRESS,
                Map.of("requestNo", "PR1", "requestType", "access", "dueDate", "Jan 1", "requestsUrl", "https://x")));
        notificationPrivacy.erase("BUYER", recipient);
        assertThat(payloadCount(normal)).isZero();
        assertThat(row(normal).get("error_code")).isEqualTo("NOTIFY_RECIPIENT_ERASED");
        assertThat(payloadCount(receipt)).isEqualTo(1);
        jdbc.sql("DELETE FROM notification_retry_payload WHERE event_id = ?")
                .param(receipt)
                .update();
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
