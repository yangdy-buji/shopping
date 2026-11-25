package com.yuanyuan.notification.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.yuanyuan.SharedContainers;
import com.yuanyuan.SharedMySql;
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
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.data.redis.autoconfigure.DataRedisConnectionDetails;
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
            "spring.mail.properties.mail.smtp.timeout=2000",
            "shop.b2b.site-url=https://site.example.test"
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
            return SharedMySql.database();
        }

        @Bean
        DataRedisConnectionDetails redis() {
            return SharedContainers.redis();
        }
    }

    @Autowired
    JdbcClient jdbc;

    @Autowired
    ApplicationEventPublisher publisher;

    @Autowired
    com.yuanyuan.b2b.api.InquiryApi inquiries;

    @Autowired
    com.yuanyuan.b2b.api.CompanyAdminApi companies;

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

    // ---------- 发送选项：语言、回信、按身份选连接（b2b-#20；身份与连接用正式的 application.yml） ----------

    static final String B2B = "self.voyageseek.2b";
    static final String B2B_FROM = "From: VoyageSeek <no-reply@voyageseekllc.com>";
    static final String PARTNERS = "partners@voyageseekllc.com";

    static NotificationSendApi.SendNowCommand inquiryConfirm(String requestId) {
        return new NotificationSendApi.SendNowCommand(
                requestId,
                "B2B_INQUIRY_CONFIRM",
                "EMAIL",
                "B2B_CONTACT",
                7L,
                ADDRESS,
                Map.of("inquiryNo", "IQ7", "items", "VS-GC-101", "verifyUrl", "https://voyageseek.test/account#t=x"));
    }

    static List<String> lastMail() {
        return SMTP.messages.getLast();
    }

    /** 正文按传输编码还原（中文正文是 base64 或 8bit）。 */
    static String body(List<String> mail) {
        String raw = String.join("\n", mail.subList(mail.indexOf("") + 1, mail.size()));
        return mail.stream().anyMatch(l -> l.equalsIgnoreCase("Content-Transfer-Encoding: base64"))
                ? new String(
                        java.util.Base64.getMimeDecoder().decode(raw.strip()), java.nio.charset.StandardCharsets.UTF_8)
                : raw;
    }

    @Test
    void retailAndB2bMailFromOneProcessUseTheirOwnSenderAndLanguage() {
        String retail = "new-device-" + UUID.randomUUID();
        assertThat(sender.sendNow(newDevice(retail)).status()).isEqualTo("SENT");
        assertThat(lastMail())
                .contains("From: VS Mall <no-reply@yuanyuan.local>")
                .noneMatch(l -> l.startsWith("Reply-To:"));

        // 联系人 id 与上面的买家 id 相同，同一请求号也不串
        assertThat(sender.sendNow(inquiryConfirm(retail), new NotificationSendApi.SendOptions(B2B, "zh-CN", PARTNERS))
                        .status())
                .isEqualTo("SENT");
        assertThat(lastMail()).contains(B2B_FROM).contains("Reply-To: " + PARTNERS);
        assertThat(body(lastMail())).contains("我们已收到您的询盘 IQ7").contains("VS-GC-101");

        String english = "iq-" + UUID.randomUUID();
        assertThat(sender.sendNow(inquiryConfirm(english), new NotificationSendApi.SendOptions(B2B, "en-US", PARTNERS))
                        .status())
                .isEqualTo("SENT");
        assertThat(lastMail()).contains(B2B_FROM).contains("Subject: We received your inquiry IQ7");

        // 没有法语版本：英文
        String french = "iq-" + UUID.randomUUID();
        sender.sendNow(inquiryConfirm(french), NotificationSendApi.SendOptions.of(B2B, "fr-FR"));
        assertThat(lastMail()).contains("Subject: We received your inquiry IQ7");
        assertThat(SMTP.accepted.get()).isEqualTo(4);
    }

    @Test
    void aRetriedB2bMailKeepsSenderLanguageAndReplyTo() {
        SMTP.dataEnd = 454;
        String requestId = "iq-" + UUID.randomUUID();
        NotificationSendApi.SendOptions zh = new NotificationSendApi.SendOptions(B2B, "zh-CN", PARTNERS);
        assertThat(sender.sendNow(inquiryConfirm(requestId), zh).status()).isEqualTo("PENDING");
        assertThat(payloadCount(requestId)).isEqualTo(1);

        SMTP.respondNormally();
        makePayloadDue(requestId);
        job().retryDue();
        assertThat(row(requestId).get("status")).isEqualTo("SENT");
        assertThat(SMTP.accepted.get()).isEqualTo(1);
        assertThat(lastMail()).contains(B2B_FROM).contains("Reply-To: " + PARTNERS);
        assertThat(body(lastMail())).contains("我们已收到您的询盘 IQ7");
        assertThat(payloadCount(requestId)).isZero();
    }

    /** 首发之前进程退出：语言与身份只剩载荷里有，任务按载荷发。 */
    @Test
    void aB2bPayloadWithoutSendLogIsDeliveredWithItsOptions() {
        String requestId = "iq-" + UUID.randomUUID();
        assertThat(payloads.save(
                        inquiryConfirm(requestId), new NotificationSendApi.SendOptions(B2B, "zh-CN", PARTNERS)))
                .isTrue();
        jdbc.sql("UPDATE notification_retry_payload SET next_attempt_at = DATE_SUB(UTC_TIMESTAMP(3), INTERVAL 1 MINUTE)"
                        + " WHERE event_id = ?")
                .param(requestId)
                .update();
        job().retryDue();
        assertThat(row(requestId).get("status")).isEqualTo("SENT");
        assertThat(lastMail()).contains(B2B_FROM).contains("Reply-To: " + PARTNERS);
        assertThat(body(lastMail())).contains("我们已收到您的询盘 IQ7");
    }

    /** 更正邮箱的两封信（b2b-#39）：渠道临时故障时都不算发出，事件补投后各发一封；通知时间只在发出后才记。 */
    @Test
    void emailChangeMailsAreRetriedAfterATemporaryFailure() {
        String old = "old." + UUID.randomUUID().toString().substring(0, 8) + "@buyer.example.test";
        String fresh = "new." + UUID.randomUUID().toString().substring(0, 8) + "@buyer.example.test";
        String no = inquiries
                .submit(new com.yuanyuan.b2b.api.SubmitInquiryCommand(
                        UUID.randomUUID().toString(),
                        com.yuanyuan.b2b.api.InquirySource.MANUAL,
                        com.yuanyuan.b2b.api.InquiryType.WHOLESALE,
                        "Retry Co",
                        "Jane",
                        old,
                        null,
                        "US",
                        null,
                        null,
                        null,
                        List.of(),
                        List.of(),
                        "en",
                        null,
                        null,
                        null,
                        null,
                        null,
                        null))
                .inquiryNo();
        long contact = jdbc.sql("SELECT contact_id FROM b2b_inquiry WHERE inquiry_no = ?")
                .param(no)
                .query(Long.class)
                .single();
        jdbc.sql("UPDATE b2b_contact SET status = 'ACTIVE', verified_at = UTC_TIMESTAMP(3) WHERE id = ?")
                .param(contact)
                .update();
        SMTP.dataEnd = 454;
        tx.executeWithoutResult(
                st -> companies.correctEmail(contact, 0, fresh, new com.yuanyuan.b2b.api.B2bViewer(1L, true)));
        long change = jdbc.sql("SELECT id FROM b2b_contact_email_change WHERE contact_id = ?")
                .param(contact)
                .query(Long.class)
                .single();
        List<String> requests = List.of("b2b-email-verify:" + change, "b2b-email-changed:" + change);
        for (String r : requests) {
            await().atMost(Duration.ofSeconds(30)).until(() -> exists(r));
            await().atMost(Duration.ofSeconds(30))
                    .untilAsserted(() -> assertThat(row(r).get("status")).isEqualTo("PENDING"));
        }
        assertThat(notified(change)).isFalse();

        SMTP.respondNormally();
        requests.forEach(this::makeDue);
        resubmit();
        for (String r : requests) {
            await().atMost(Duration.ofSeconds(30))
                    .untilAsserted(() -> assertThat(row(r).get("status")).isEqualTo("SENT"));
        }
        await().atMost(Duration.ofSeconds(30)).until(() -> notified(change));
        await().atMost(Duration.ofSeconds(30))
                .until(() -> jdbc.sql("SELECT COUNT(*) FROM EVENT_PUBLICATION WHERE completion_date IS NULL"
                                        + " AND serialized_event LIKE ? AND listener_id LIKE '%EmailChanged%'")
                                .param("%" + change + "%")
                                .query(Long.class)
                                .single()
                        == 0);
        // 每种一封，不因补投多发
        for (String r : requests) {
            assertThat(jdbc.sql("SELECT COUNT(*) FROM notification_send_log WHERE event_id = ?")
                            .param(r)
                            .query(Long.class)
                            .single())
                    .isEqualTo(1);
        }
    }

    /** 地址被永久拒绝：监听器正常结束，但没有通知到，不记通知时间。 */
    @Test
    void aRejectedNoticeIsNotCountedAsDelivered() {
        String old = "gone." + UUID.randomUUID().toString().substring(0, 8) + "@buyer.example.test";
        String no = inquiries
                .submit(new com.yuanyuan.b2b.api.SubmitInquiryCommand(
                        UUID.randomUUID().toString(),
                        com.yuanyuan.b2b.api.InquirySource.MANUAL,
                        com.yuanyuan.b2b.api.InquiryType.WHOLESALE,
                        "Gone Co",
                        "Jane",
                        old,
                        null,
                        "US",
                        null,
                        null,
                        null,
                        List.of(),
                        List.of(),
                        "en",
                        null,
                        null,
                        null,
                        null,
                        null,
                        null))
                .inquiryNo();
        long contact = jdbc.sql("SELECT contact_id FROM b2b_inquiry WHERE inquiry_no = ?")
                .param(no)
                .query(Long.class)
                .single();
        jdbc.sql("UPDATE b2b_contact SET status = 'ACTIVE' WHERE id = ?")
                .param(contact)
                .update();
        SMTP.dataEnd = 554;
        tx.executeWithoutResult(
                st -> companies.correctEmail(contact, 0, "n" + old, new com.yuanyuan.b2b.api.B2bViewer(1L, true)));
        long change = jdbc.sql("SELECT id FROM b2b_contact_email_change WHERE contact_id = ?")
                .param(contact)
                .query(Long.class)
                .single();
        String r = "b2b-email-changed:" + change;
        await().atMost(Duration.ofSeconds(30)).until(() -> exists(r));
        await().atMost(Duration.ofSeconds(30))
                .untilAsserted(() -> assertThat(row(r).get("status")).isEqualTo("FAILED"));
        await().atMost(Duration.ofSeconds(30))
                .until(() -> jdbc.sql("SELECT COUNT(*) FROM EVENT_PUBLICATION WHERE completion_date IS NULL"
                                        + " AND serialized_event LIKE ? AND listener_id LIKE '%noticeOld%'")
                                .param("%" + change + "%")
                                .query(Long.class)
                                .single()
                        == 0);
        assertThat(notified(change)).isFalse();
    }

    boolean notified(long change) {
        return jdbc.sql("SELECT notified_at IS NOT NULL FROM b2b_contact_email_change WHERE id = ?")
                .param(change)
                .query(Boolean.class)
                .single();
    }

    /** 预置模板：采购商六种各中英文、员工三种；变量与约定一致，每种都真的发得出去。 */
    @Test
    void everyB2bTemplateHasTheAgreedVariablesAndCanBeSent() {
        Map<String, List<String>> variables = Map.of(
                "B2B_INQUIRY_CONFIRM",
                List.of("inquiryNo", "items", "verifyUrl"),
                "B2B_LOGIN_LINK",
                List.of("loginUrl"),
                "B2B_QUOTE_SENT",
                List.of("quoteNo", "accountUrl"),
                "B2B_CHAT_REPLY_OFFLINE",
                List.of("accountUrl"),
                "B2B_EMAIL_CHANGED",
                List.of(),
                "B2B_EMAIL_VERIFY",
                List.of("verifyUrl"),
                "B2B_STAFF_NEW_OPPORTUNITY",
                List.of("opportunityNo", "inquiryType", "source", "market", "items", "opportunityUrl"),
                "B2B_STAFF_FOLLOW_DUE",
                List.of("opportunityNo", "reason", "dueAt", "opportunityUrl"),
                "B2B_STAFF_MESSAGE_PENDING",
                List.of("sessionNo", "waitingSince", "chatUrl"));
        variables.forEach((template, names) -> {
            boolean staff = template.startsWith("B2B_STAFF_");
            for (String locale : staff ? List.of("en-US") : List.of("en-US", "zh-CN")) {
                Map<String, String> stored = jdbc.sql("""
                                SELECT category, subject, body FROM notification_template
                                 WHERE template_code = ? AND channel = 'EMAIL' AND locale = ? AND status = 'ACTIVE'""")
                        .params(template, locale)
                        .query((rs, i) -> Map.of(
                                "category", rs.getString(1), "subject", rs.getString(2), "body", rs.getString(3)))
                        .single();
                assertThat(stored.get("category")).as(template).isEqualTo(staff ? "OPS" : "TRANSACTIONAL");
                assertThat(com.yuanyuan.notification.domain.TemplateVariables.of(
                                stored.get("subject"), stored.get("body")))
                        .as(template + " " + locale)
                        .containsExactlyInAnyOrderElementsOf(names);
                Map<String, String> values = new java.util.HashMap<>();
                names.forEach(n -> values.put(n, "v-" + n));
                assertThat(sender.sendNow(
                                        new NotificationSendApi.SendNowCommand(
                                                "tpl-" + UUID.randomUUID(),
                                                template,
                                                "EMAIL",
                                                staff ? "ADMIN" : "B2B_CONTACT",
                                                7L,
                                                ADDRESS,
                                                values),
                                        NotificationSendApi.SendOptions.of(B2B, locale))
                                .status())
                        .as(template + " " + locale)
                        .isEqualTo("SENT");
                assertThat(lastMail()).contains(B2B_FROM);
                names.stream()
                        .filter(n -> stored.get("body").contains("{{" + n + "}}"))
                        .forEach(n -> assertThat(body(lastMail())).contains("v-" + n));
            }
        });
        assertThat(SMTP.accepted.get()).isEqualTo(15);
    }
}
