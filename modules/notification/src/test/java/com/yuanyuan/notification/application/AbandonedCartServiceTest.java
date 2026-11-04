package com.yuanyuan.notification.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.yuanyuan.common.config.SysConfig;
import com.yuanyuan.notification.api.AbandonedCartSource;
import com.yuanyuan.notification.api.NotificationPreferenceApi;
import com.yuanyuan.notification.api.NotificationSendApi;
import com.yuanyuan.notification.api.PreferenceKey;
import com.yuanyuan.notification.api.RecipientResolver;
import com.yuanyuan.notification.infrastructure.SendLogMapper;
import com.yuanyuan.notification.infrastructure.SuppressionMapper;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.ObjectProvider;

/** 弃购邮件（通知与统计 §2.1；变更 iteration-5 #158–#161）。 */
class AbandonedCartServiceTest {

    static final Instant NOW = Instant.parse("2026-11-04T20:00:00Z");
    static final Instant UPDATED = NOW.minus(Duration.ofHours(5));

    AbandonedCartSource carts = mock(AbandonedCartSource.class);
    NotificationPreferenceApi prefs = mock(NotificationPreferenceApi.class);
    RecipientResolver recipients = mock(RecipientResolver.class);
    SuppressionMapper suppression = mock(SuppressionMapper.class);
    SendLogMapper logs = mock(SendLogMapper.class);
    NotificationSendApi sender = mock(NotificationSendApi.class);
    SysConfig config = mock(SysConfig.class);
    AbandonedCartService service;

    @SuppressWarnings("unchecked")
    @BeforeEach
    void setUp() {
        ObjectProvider<SysConfig> configs = mock(ObjectProvider.class);
        when(configs.getIfAvailable()).thenReturn(config);
        service = new AbandonedCartService(
                carts,
                prefs,
                recipients,
                suppression,
                logs,
                sender,
                configs,
                Clock.fixed(NOW, ZoneOffset.UTC),
                "https://www.x.test");
        when(config.getBoolean("notification.abandoned-cart.enabled", false)).thenReturn(true);
        when(config.getDuration(eq("notification.abandoned-cart.max-age"), any()))
                .thenReturn(Duration.ofHours(28));
        when(config.getDuration(eq("notification.abandoned-cart.min-age"), any()))
                .thenReturn(Duration.ofHours(4));
        when(config.getDuration(eq("notification.abandoned-cart.frequency"), any()))
                .thenReturn(Duration.ofDays(7));
        when(config.getInt(eq("notification.abandoned-cart.max-per-run"), anyInt()))
                .thenReturn(1000);
        when(carts.candidates(any(), any(), anyLong(), anyInt()))
                .thenReturn(List.of(new AbandonedCartSource.Candidate(7L, UPDATED)));
        when(prefs.isOptedIn(7L, PreferenceKey.MARKETING_EMAIL)).thenReturn(true);
        when(recipients.resolve(7L))
                .thenReturn(Optional.of(new RecipientResolver.Recipient(7L, "a@example.com", null, "en-US")));
        when(carts.digest(7L, UPDATED, 3))
                .thenReturn(Optional.of(new AbandonedCartSource.Digest(List.of("Blue Mug", "Red Mug"), 0)));
        when(sender.sendNow(any())).thenReturn(new NotificationSendApi.SendResult("M1", "SENT"));
    }

    @Test
    void offByDefault() {
        when(config.getBoolean("notification.abandoned-cart.enabled", false)).thenReturn(false);
        assertThat(service.run()).isZero();
        verify(carts, never()).candidates(any(), any(), anyLong(), anyInt());
    }

    @Test
    void scansTheConfiguredWindowAndSendsOnePerCartUpdate() {
        assertThat(service.run()).isEqualTo(1);
        verify(carts).candidates(NOW.minus(Duration.ofHours(28)), NOW.minus(Duration.ofHours(4)), 0L, 200);
        ArgumentCaptor<NotificationSendApi.SendNowCommand> cmd =
                ArgumentCaptor.forClass(NotificationSendApi.SendNowCommand.class);
        verify(sender).sendNow(cmd.capture());
        assertThat(cmd.getValue().requestId()).isEqualTo("ABANDONED_CART:7:" + UPDATED.toEpochMilli());
        assertThat(cmd.getValue().templateCode()).isEqualTo("ABANDONED_CART");
        assertThat(cmd.getValue().variables().get("items")).isEqualTo("- Blue Mug\n- Red Mug");
        assertThat(cmd.getValue().variables().get("cartUrl"))
                .isEqualTo("https://www.x.test/cart?utm_source=email&utm_medium=email&utm_campaign=abandoned_cart");
    }

    @Test
    void skipsWithoutConsent() {
        when(prefs.isOptedIn(7L, PreferenceKey.MARKETING_EMAIL)).thenReturn(false);
        assertThat(service.run()).isZero();
        verify(sender, never()).sendNow(any());
    }

    @Test
    void frequencyCapUsesTheSendLogWindow() {
        when(logs.countSince(
                        eq("BUYER"),
                        eq(7L),
                        eq("ABANDONED_CART"),
                        eq(java.time.LocalDateTime.ofInstant(NOW.minus(Duration.ofDays(7)), ZoneOffset.UTC))))
                .thenReturn(1);
        assertThat(service.run()).isZero();
        verify(sender, never()).sendNow(any());
    }

    @Test
    void skipsSuppressedAddressesAndCartsWithNothingToRemind() {
        when(suppression.countAnyScope(eq("EMAIL"), anyString())).thenReturn(1);
        assertThat(service.run()).isZero();
        when(suppression.countAnyScope(eq("EMAIL"), anyString())).thenReturn(0);
        when(carts.digest(7L, UPDATED, 3)).thenReturn(Optional.empty());
        assertThat(service.run()).isZero();
        verify(sender, never()).sendNow(any());
    }

    @Test
    void oneFailureDoesNotStopTheRestAndCapLimitsARun() {
        when(carts.candidates(any(), any(), anyLong(), anyInt()))
                .thenReturn(List.of(
                        new AbandonedCartSource.Candidate(6L, UPDATED),
                        new AbandonedCartSource.Candidate(7L, UPDATED),
                        new AbandonedCartSource.Candidate(8L, UPDATED)));
        when(prefs.isOptedIn(6L, PreferenceKey.MARKETING_EMAIL)).thenThrow(new IllegalStateException("boom"));
        when(prefs.isOptedIn(8L, PreferenceKey.MARKETING_EMAIL)).thenReturn(true);
        when(recipients.resolve(8L))
                .thenReturn(Optional.of(new RecipientResolver.Recipient(8L, "b@example.com", null, "en-US")));
        when(carts.digest(8L, UPDATED, 3)).thenReturn(Optional.of(new AbandonedCartSource.Digest(List.of("Mug"), 0)));
        when(config.getInt(eq("notification.abandoned-cart.max-per-run"), anyInt()))
                .thenReturn(1);
        assertThat(service.run()).isEqualTo(1);
        verify(sender, times(1)).sendNow(any());
    }

    @Test
    void variablesListMoreCountWithoutPrices() {
        Map<String, String> v =
                AbandonedCartService.variables(new AbandonedCartSource.Digest(List.of("A", "B", "C"), 2), "https://x");
        assertThat(v.get("moreItems")).contains("and 2 more");
        assertThat(String.join("", v.values())).doesNotContain("$");
    }
}
