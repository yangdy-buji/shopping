package com.yuanyuan.notification.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.yuanyuan.common.BizException;
import com.yuanyuan.common.crypto.Hashes;
import com.yuanyuan.events.user.ConsentChanged;
import com.yuanyuan.notification.api.MarketingConsentGateway;
import com.yuanyuan.notification.api.PreferenceKey;
import com.yuanyuan.notification.api.RecipientResolver;
import com.yuanyuan.notification.infrastructure.PreferenceMapper;
import com.yuanyuan.notification.infrastructure.PreferenceRow;
import com.yuanyuan.notification.infrastructure.SuppressionMapper;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.InOrder;

/** 通知偏好（同意副本、抑制名单联动、回读；变更 iteration-5 #150–#157）。 */
class PreferenceServiceTest {

    static final Instant NOW = Instant.parse("2026-11-04T10:00:00Z");
    static final String EMAIL = "a@example.com";

    PreferenceMapper prefs = mock(PreferenceMapper.class);
    SuppressionMapper suppression = mock(SuppressionMapper.class);
    MarketingConsentGateway consents = mock(MarketingConsentGateway.class);
    RecipientResolver recipients = mock(RecipientResolver.class);
    UnsubscribeTokens tokens = mock(UnsubscribeTokens.class);
    PreferenceService service =
            new PreferenceService(prefs, suppression, consents, recipients, tokens, Clock.fixed(NOW, ZoneOffset.UTC));

    @BeforeEach
    void setUp() {
        when(recipients.resolve(7L)).thenReturn(Optional.of(new RecipientResolver.Recipient(7L, EMAIL, null, "en-US")));
    }

    static PreferenceRow row(boolean optedIn) {
        PreferenceRow r = new PreferenceRow();
        r.optedIn = optedIn;
        return r;
    }

    @Test
    void marketingWithoutAnyRecordIsNotConsented() {
        when(consents.current(7L, "EMAIL")).thenReturn(Optional.empty());
        assertThat(service.isOptedIn(7L, PreferenceKey.MARKETING_EMAIL)).isFalse();
        verify(prefs, never()).upsert(any(), anyLong(), any(), any(), anyBoolean(), any(), any(), any());
    }

    private static long anyLong() {
        return org.mockito.ArgumentMatchers.anyLong();
    }

    @Test
    void marketingFallsBackToTheConsentSourceOnceAndKeepsACopy() {
        when(prefs.find("BUYER", 7L, "MARKETING", "EMAIL")).thenReturn(null, row(true));
        when(consents.current(7L, "EMAIL")).thenReturn(Optional.of(true));
        assertThat(service.isOptedIn(7L, PreferenceKey.MARKETING_EMAIL)).isTrue();
        verify(prefs).upsert(eq("BUYER"), eq(7L), eq("MARKETING"), eq("EMAIL"), eq(true), anyString(), any(), any());
    }

    @Test
    void locallyStoredPreferencesDefaultOn() {
        assertThat(service.isOptedIn(7L, PreferenceKey.REVIEW_INVITATION_EMAIL)).isTrue();
        assertThat(service.isOptedIn(7L, PreferenceKey.MARKETING_INBOX)).isTrue();
        assertThat(service.isOptedIn(7L, PreferenceKey.TRANSACTIONAL_SMS)).isTrue();
    }

    @Test
    void optOutTakesEffectLocallyBeforeCallingTheConsentSource() {
        when(prefs.find("BUYER", 7L, "MARKETING", "EMAIL")).thenReturn(row(false));
        service.update(7L, PreferenceKey.MARKETING_EMAIL, false, null);
        InOrder order = inOrder(prefs, suppression, consents);
        order.verify(prefs)
                .upsert(eq("BUYER"), eq(7L), eq("MARKETING"), eq("EMAIL"), eq(false), anyString(), any(), any());
        order.verify(suppression).addUnsubscribe(eq("EMAIL"), eq(Hashes.emailHash(EMAIL)), any());
        order.verify(consents).record(any());
    }

    @Test
    void optInGoesToTheConsentSourceFirstAndClearsOnlyTheUnsubscribeRecord() {
        when(prefs.find("BUYER", 7L, "MARKETING", "EMAIL")).thenReturn(row(true));
        service.update(7L, PreferenceKey.MARKETING_EMAIL, true, null);
        InOrder order = inOrder(consents, prefs, suppression);
        order.verify(consents).record(any());
        order.verify(prefs)
                .upsert(eq("BUYER"), eq(7L), eq("MARKETING"), eq("EMAIL"), eq(true), anyString(), any(), any());
        order.verify(suppression).removeUnsubscribe("EMAIL", Hashes.emailHash(EMAIL));
    }

    @Test
    void smsCannotBeTurnedOnBeforeTheProviderExists() {
        assertThatThrownBy(() -> service.update(7L, PreferenceKey.MARKETING_SMS, true, null))
                .isInstanceOf(BizException.class)
                .hasFieldOrPropertyWithValue("code", "NOTIFY_PREFERENCE_NOT_AVAILABLE");
        service.update(7L, PreferenceKey.TRANSACTIONAL_SMS, false, null);
        verify(prefs).upsert(eq("BUYER"), eq(7L), eq("TRANSACTIONAL"), eq("SMS"), eq(false), anyString(), any(), any());
    }

    @Test
    void reviewPreferenceStaysInThisModule() {
        service.update(7L, PreferenceKey.REVIEW_INVITATION_EMAIL, false, null);
        verify(prefs)
                .upsert(eq("BUYER"), eq(7L), eq("REVIEW_INVITE"), eq("EMAIL"), eq(false), anyString(), any(), any());
        verify(consents, never()).record(any());
        verify(suppression, never()).addUnsubscribe(any(), any(), any());
    }

    @Test
    void closedAccountsWriteNothing() {
        when(recipients.resolve(8L)).thenReturn(Optional.empty());
        when(tokens.verify("t"))
                .thenReturn(Optional.of(new UnsubscribeTokens.Parsed(8L, PreferenceKey.MARKETING_EMAIL)));
        assertThat(service.unsubscribe("t", null)).contains(PreferenceKey.MARKETING_EMAIL);
        service.update(8L, PreferenceKey.REVIEW_INVITATION_EMAIL, false, null);
        verify(prefs, never()).upsert(any(), anyLong(), any(), any(), anyBoolean(), any(), any(), any());
        verify(consents, never()).record(any());
    }

    @Test
    void staleGrantEventDoesNotClearANewerUnsubscribe() {
        // 副本按时间写入，较旧的 GRANTED 不改变已是 0 的行：看最终状态，不删退订记录
        when(prefs.find("BUYER", 7L, "MARKETING", "EMAIL")).thenReturn(row(false));
        new ConsentCopyListener(service, recipients)
                .on(new ConsentChanged(
                        "e1",
                        "USER:7",
                        NOW.minusSeconds(60),
                        "USER",
                        "7",
                        "MARKETING_EMAIL",
                        "GRANTED",
                        "FORM",
                        "v1",
                        null));
        verify(suppression, never()).removeUnsubscribe(any(), any());
    }

    @Test
    void signUpDenialDoesNotWriteSuppressionAndOtherPurposesAreIgnored() {
        when(prefs.find("BUYER", 7L, "MARKETING", "EMAIL")).thenReturn(row(false));
        ConsentCopyListener listener = new ConsentCopyListener(service, recipients);
        listener.on(new ConsentChanged(
                "e2", "USER:7", NOW, "USER", "7", "MARKETING_EMAIL", "DENIED", "SIGN_UP", "v1", null));
        verify(suppression, never()).addUnsubscribe(any(), any(), any());
        listener.on(new ConsentChanged("e3", "USER:7", NOW, "USER", "7", "ADVERTISING", "DENIED", "GPC", "v1", null));
        listener.on(new ConsentChanged(
                "e4", "VISITOR:a", NOW, "VISITOR", "a", "MARKETING_EMAIL", "DENIED", "FORM", "v1", null));
        verify(prefs).upsert(any(), anyLong(), any(), any(), anyBoolean(), any(), any(), any());
    }

    @Test
    void bounceSuppressionIsAllScope() {
        service.suppress("EMAIL", EMAIL, com.yuanyuan.notification.api.SuppressionApi.Reason.COMPLAINT);
        verify(suppression).addAllScope(eq("EMAIL"), eq(Hashes.emailHash(EMAIL)), eq("COMPLAINT"), any());
    }
}
