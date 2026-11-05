package com.yuanyuan.notification.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.yuanyuan.common.crypto.AesGcmSecretCipher;
import com.yuanyuan.common.crypto.SecretCipher;
import com.yuanyuan.common.job.JobHeartbeat;
import com.yuanyuan.notification.api.NotificationSendApi.SendNowCommand;
import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.simple.JdbcClient;

/** 载荷的判定、加解密往返与失败时不影响发送；对真实库的行为见 app NotificationRetryIntegrationTest。 */
class SyncRetryPayloadsTest {

    final JdbcClient jdbc = mock(JdbcClient.class);
    final SecretCipher cipher = new AesGcmSecretCipher(new byte[32]);
    final SyncRetryPayloads payloads = new SyncRetryPayloads(jdbc, cipher, Clock.systemUTC());

    static SendNowCommand cmd(String template, String channel) {
        return new SendNowCommand("R1", template, channel, "BUYER", 7L, "a@example.test", Map.of("k", "v"));
    }

    @Test
    void oneTimeContentAndOtherChannelsAreNotRetried() {
        assertThat(payloads.eligible(cmd("AUTH_NEW_DEVICE", "EMAIL"))).isTrue();
        assertThat(payloads.eligible(cmd("AUTH_OTP", "EMAIL"))).isFalse();
        assertThat(payloads.eligible(cmd("ABANDONED_CART", "EMAIL"))).isFalse();
        assertThat(payloads.eligible(cmd("AUTH_NEW_DEVICE", "INBOX"))).isFalse();
        assertThat(payloads.eligible(cmd("AUTH_NEW_DEVICE", "SMS"))).isFalse();
    }

    @Test
    void privacyTemplatesGetPriorityAndMoreAttempts() {
        assertThat(SyncRetryPayloads.priority("PRIVACY_REQUEST_RECEIVED")).isTrue();
        assertThat(SyncRetryPayloads.priority("ACCOUNT_CLOSED")).isTrue();
        assertThat(SyncRetryPayloads.priority("AUTH_NEW_DEVICE")).isFalse();
        assertThat(payloads.maxAttempts("ACCOUNT_CLOSED")).isEqualTo(SyncRetryPayloads.PRIORITY_MAX_ATTEMPTS);
        assertThat(payloads.maxAttempts("AUTH_NEW_DEVICE")).isEqualTo(NotificationSendService.MAX_ATTEMPTS);
        // 约 23 小时的重试窗口要落在载荷有效期内
        Duration total = Duration.ZERO;
        for (int i = 0; i < SyncRetryPayloads.PRIORITY_MAX_ATTEMPTS - 1; i++) {
            total = total.plus(NotificationSendService.backoff(i));
        }
        assertThat(total).isLessThan(SyncRetryPayloads.PRIORITY_TTL);
        Duration normal = Duration.ZERO;
        for (int i = 0; i < NotificationSendService.MAX_ATTEMPTS - 1; i++) {
            normal = normal.plus(NotificationSendService.backoff(i));
        }
        assertThat(normal).isLessThan(SyncRetryPayloads.TTL);
    }

    @Test
    void encryptedPayloadRoundTripsThroughOpen() throws Exception {
        byte[] cipherText = cipher.encrypt(tools.jackson.databind.json.JsonMapper.builder()
                .build()
                .writeValueAsBytes(new SyncRetryPayloads.Plain("a@example.test", Map.of("k", "v"))));
        SendNowCommand opened =
                payloads.open(new SyncRetryPayloads.Stored("R1", "AUTH_NEW_DEVICE", "EMAIL", "BUYER", 7L, cipherText));
        assertThat(opened)
                .isEqualTo(new SendNowCommand(
                        "R1", "AUTH_NEW_DEVICE", "EMAIL", "BUYER", 7L, "a@example.test", Map.of("k", "v")));
    }

    /** 密钥不可用或库写失败：返回 false，调用方退回只试一次，不让发信路径报错。 */
    @Test
    void storageFailuresNeverPropagate() {
        SecretCipher broken = mock(SecretCipher.class);
        when(broken.encrypt(any())).thenThrow(new IllegalStateException("no key"));
        assertThat(new SyncRetryPayloads(jdbc, broken, Clock.systemUTC()).save(cmd("AUTH_NEW_DEVICE", "EMAIL")))
                .isFalse();

        when(jdbc.sql(anyString())).thenThrow(new IllegalStateException("db down"));
        assertThat(payloads.save(cmd("AUTH_NEW_DEVICE", "EMAIL"))).isFalse();
        payloads.delay(cmd("AUTH_NEW_DEVICE", "EMAIL"), Duration.ofMinutes(1));
        payloads.clear(cmd("AUTH_NEW_DEVICE", "EMAIL"));
    }

    @Test
    void guestsCannotBeErasedById() {
        assertThat(payloads.eraseRecipient("GUEST", 0)).isZero();
        verify(jdbc, never()).sql(anyString());
    }

    /** 一条坏载荷（解不开）不影响其他条，心跳照常。 */
    @Test
    void jobSurvivesABadPayload() {
        SyncRetryPayloads store = mock(SyncRetryPayloads.class);
        NotificationSendService sender = mock(NotificationSendService.class);
        JobHeartbeat heartbeat = mock(JobHeartbeat.class);
        SyncRetryPayloads.Stored bad = new SyncRetryPayloads.Stored("R1", "T", "EMAIL", "BUYER", 7L, new byte[1]);
        SyncRetryPayloads.Stored good = new SyncRetryPayloads.Stored("R2", "T", "EMAIL", "BUYER", 7L, new byte[1]);
        SendNowCommand opened = cmd("T", "EMAIL");
        when(store.expired(SyncSendRetryJob.BATCH)).thenReturn(List.of());
        when(store.due(SyncSendRetryJob.BATCH)).thenReturn(List.of(bad, good));
        when(store.open(bad)).thenThrow(new IllegalStateException("decrypt failed"));
        when(store.open(good)).thenReturn(opened);
        new SyncSendRetryJob(store, sender, heartbeat).run();
        verify(sender).deliverDurable(opened);
        verify(heartbeat).success(SyncSendRetryJob.NAME);
    }
}
