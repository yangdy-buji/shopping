package com.yuanyuan.notification.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.yuanyuan.channel.messaging.api.MessageChannel;
import com.yuanyuan.common.config.SysConfig;
import com.yuanyuan.common.crypto.SecurityKeys;
import com.yuanyuan.notification.api.NotificationPreferenceApi;
import com.yuanyuan.notification.api.NotificationSendApi.SendNowCommand;
import com.yuanyuan.notification.api.PreferenceKey;
import com.yuanyuan.notification.infrastructure.NotificationTemplateMapper;
import com.yuanyuan.notification.infrastructure.NotificationTemplateRow;
import com.yuanyuan.notification.infrastructure.SuppressionMapper;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;

/** 发送前合规关口（变更 iteration-5 #153–#155）。 */
class SendPolicyTest {

    NotificationPreferenceApi prefs = mock(NotificationPreferenceApi.class);
    SuppressionMapper suppression = mock(SuppressionMapper.class);
    NotificationTemplateMapper templates = mock(NotificationTemplateMapper.class);
    SysConfig config = mock(SysConfig.class);
    SendPolicy policy;

    @SuppressWarnings("unchecked")
    @BeforeEach
    void setUp() {
        ObjectProvider<SecurityKeys> keys = mock(ObjectProvider.class);
        SecurityKeys k = mock(SecurityKeys.class);
        when(k.hmacKey()).thenReturn("test-key-test-key-test-key-test!".getBytes());
        when(keys.getObject()).thenReturn(k);
        ObjectProvider<SysConfig> configs = mock(ObjectProvider.class);
        when(configs.getIfAvailable()).thenReturn(config);
        when(config.getString(anyString(), anyString())).thenAnswer(i -> i.getArgument(1));
        when(config.getString("site.legal.address", "")).thenReturn("30 N Gould St");
        when(config.getString("site.legal.entity-name", "")).thenReturn("VoyageSeek LLC");
        NotificationTemplateRow footer = new NotificationTemplateRow();
        footer.body = "Unsubscribe: {{unsubscribeUrl}}\\n{{companyName}}, {{companyAddress}}";
        when(templates.selectList(any())).thenReturn(List.of(footer));
        policy = new SendPolicy(
                prefs, suppression, templates, new UnsubscribeTokens(keys), configs, "https://www.x.test");
    }

    static SendNowCommand cmd(String template, String channel, String recipientType) {
        return new SendNowCommand("R1", template, channel, recipientType, 7L, "a@example.com", Map.of());
    }

    @Test
    void marketingEmailNeedsConsent() {
        when(prefs.isOptedIn(7L, PreferenceKey.MARKETING_EMAIL)).thenReturn(false);
        SendPolicy.Verdict v =
                policy.evaluate(cmd("ABANDONED_CART", "EMAIL", "BUYER"), MessageChannel.EMAIL, "MARKETING", "h");
        assertThat(v.blockedStatus()).isEqualTo("SUPPRESSED");
        assertThat(v.blockedCode()).isEqualTo(SendPolicy.CODE_NO_CONSENT);
    }

    @Test
    void marketingEmailIsBlockedByAnySuppressionScope() {
        when(prefs.isOptedIn(7L, PreferenceKey.MARKETING_EMAIL)).thenReturn(true);
        when(suppression.countAnyScope("EMAIL", "h")).thenReturn(1);
        assertThat(policy.evaluate(cmd("ABANDONED_CART", "EMAIL", "BUYER"), MessageChannel.EMAIL, "MARKETING", "h")
                        .blockedCode())
                .isEqualTo(SendPolicy.CODE_SUPPRESSED);
    }

    @Test
    void marketingEmailWithoutPostalAddressFailsVisibly() {
        when(prefs.isOptedIn(7L, PreferenceKey.MARKETING_EMAIL)).thenReturn(true);
        when(config.getString("site.legal.address", "")).thenReturn(" ");
        SendPolicy.Verdict v =
                policy.evaluate(cmd("ABANDONED_CART", "EMAIL", "BUYER"), MessageChannel.EMAIL, "MARKETING", "h");
        assertThat(v.blockedStatus()).isEqualTo("FAILED");
    }

    @Test
    void marketingEmailGetsFooterAndOneClickHeaders() {
        when(prefs.isOptedIn(7L, PreferenceKey.MARKETING_EMAIL)).thenReturn(true);
        SendPolicy.Verdict v =
                policy.evaluate(cmd("ABANDONED_CART", "EMAIL", "BUYER"), MessageChannel.EMAIL, "MARKETING", "h");
        assertThat(v.blocked()).isFalse();
        assertThat(v.footer())
                .contains("https://www.x.test/unsubscribe?token=7.m.")
                .contains("VoyageSeek LLC, 30 N Gould St");
        assertThat(v.headers().get("List-Unsubscribe"))
                .startsWith("<https://www.x.test/api/buyer/v1/notifications/unsubscribe?token=7.m.")
                .endsWith(">");
        assertThat(v.headers().get("List-Unsubscribe-Post")).isEqualTo("List-Unsubscribe=One-Click");
    }

    @Test
    void backInStockFollowsItsOwnPreferenceNotMarketingConsent() {
        when(prefs.isOptedIn(7L, PreferenceKey.BACK_IN_STOCK_EMAIL)).thenReturn(true);
        when(prefs.isOptedIn(7L, PreferenceKey.MARKETING_EMAIL)).thenReturn(false);
        when(suppression.countAnyScope("EMAIL", "h")).thenReturn(1); // MARKETING 范围的退订不拦（之后的明确订阅，#201）
        SendPolicy.Verdict v =
                policy.evaluate(cmd("BACK_IN_STOCK", "EMAIL", "BUYER"), MessageChannel.EMAIL, "MARKETING", "h");
        assertThat(v.blocked()).isFalse();
        assertThat(v.footer()).contains("/unsubscribe?token=7.b.").contains("VoyageSeek LLC, 30 N Gould St");
        assertThat(v.headers().get("List-Unsubscribe")).contains("token=7.b.");
        assertThat(v.headers().get("List-Unsubscribe-Post")).isEqualTo("List-Unsubscribe=One-Click");
    }

    @Test
    void backInStockIsBlockedWhenItsPreferenceIsOffOrNoPostalAddress() {
        when(prefs.isOptedIn(7L, PreferenceKey.BACK_IN_STOCK_EMAIL)).thenReturn(false);
        assertThat(policy.evaluate(cmd("BACK_IN_STOCK", "EMAIL", "BUYER"), MessageChannel.EMAIL, "MARKETING", "h")
                        .blockedCode())
                .isEqualTo(SendPolicy.CODE_PREFERENCE_OFF);
        when(prefs.isOptedIn(7L, PreferenceKey.BACK_IN_STOCK_EMAIL)).thenReturn(true);
        when(config.getString("site.legal.address", "")).thenReturn(" ");
        assertThat(policy.evaluate(cmd("BACK_IN_STOCK", "EMAIL", "BUYER"), MessageChannel.EMAIL, "MARKETING", "h")
                        .blockedStatus())
                .isEqualTo("FAILED");
    }

    @Test
    void backInStockInboxFollowsTheInboxPreference() {
        when(prefs.isOptedIn(7L, PreferenceKey.MARKETING_INBOX)).thenReturn(false);
        assertThat(policy.evaluate(cmd("BACK_IN_STOCK", "INBOX", "BUYER"), MessageChannel.INBOX, "MARKETING", "h")
                        .blockedCode())
                .isEqualTo(SendPolicy.CODE_PREFERENCE_OFF);
    }

    @Test
    void marketingSmsAndNonBuyersAreAlwaysBlocked() {
        assertThat(policy.evaluate(cmd("X", "SMS", "BUYER"), MessageChannel.SMS, "MARKETING", "h")
                        .blockedCode())
                .isEqualTo(SendPolicy.CODE_SMS_NOT_ENABLED);
        assertThat(policy.evaluate(cmd("X", "EMAIL", "ADMIN"), MessageChannel.EMAIL, "MARKETING", "h")
                        .blocked())
                .isTrue();
    }

    @Test
    void inboxMarketingFollowsItsOwnPreference() {
        when(prefs.isOptedIn(7L, PreferenceKey.MARKETING_INBOX)).thenReturn(true);
        assertThat(policy.evaluate(cmd("COUPON_NOTICE", "INBOX", "BUYER"), MessageChannel.INBOX, "MARKETING", "h"))
                .isEqualTo(SendPolicy.Verdict.ALLOW);
        when(prefs.isOptedIn(7L, PreferenceKey.MARKETING_INBOX)).thenReturn(false);
        assertThat(policy.evaluate(cmd("COUPON_NOTICE", "INBOX", "BUYER"), MessageChannel.INBOX, "MARKETING", "h")
                        .blockedCode())
                .isEqualTo(SendPolicy.CODE_PREFERENCE_OFF);
    }

    @Test
    void reviewInvitationsFollowUnifiedPreferenceAndCarryHeaders() {
        when(prefs.isOptedIn(7L, PreferenceKey.REVIEW_INVITATION_EMAIL)).thenReturn(false);
        assertThat(policy.evaluate(
                                cmd("REVIEW_INVITATION", "EMAIL", "BUYER"), MessageChannel.EMAIL, "TRANSACTIONAL", "h")
                        .blockedCode())
                .isEqualTo(SendPolicy.CODE_PREFERENCE_OFF);
        when(prefs.isOptedIn(7L, PreferenceKey.REVIEW_INVITATION_EMAIL)).thenReturn(true);
        SendPolicy.Verdict v = policy.evaluate(
                cmd("REVIEW_INVITATION_UPDATE", "EMAIL", "BUYER"), MessageChannel.EMAIL, "TRANSACTIONAL", "h");
        assertThat(v.blocked()).isFalse();
        assertThat(v.footer()).isNull();
        assertThat(v.headers().get("List-Unsubscribe")).contains("token=7.r.");
    }

    @Test
    void transactionalMessagesAreNotAffectedByMarketingOptOut() {
        when(prefs.isOptedIn(any(Long.class), any())).thenReturn(false);
        assertThat(policy.evaluate(cmd("ORDER_SHIPPED", "EMAIL", "BUYER"), MessageChannel.EMAIL, "TRANSACTIONAL", "h"))
                .isEqualTo(SendPolicy.Verdict.ALLOW);
        assertThat(policy.evaluate(cmd("DISPUTE_OPENED", "EMAIL", "ADMIN"), MessageChannel.EMAIL, "OPS", "h"))
                .isEqualTo(SendPolicy.Verdict.ALLOW);
        assertThat(policy.evaluate(cmd("ORDER_SHIPPED", "SMS", "BUYER"), MessageChannel.SMS, "TRANSACTIONAL", "h")
                        .blockedCode())
                .as("事务类短信可关闭")
                .isEqualTo(SendPolicy.CODE_PREFERENCE_OFF);
    }

    @Test
    void tokensAreScopedAndTamperProof() {
        @SuppressWarnings("unchecked")
        ObjectProvider<SecurityKeys> keys = mock(ObjectProvider.class);
        SecurityKeys k = mock(SecurityKeys.class);
        when(k.hmacKey()).thenReturn("another-key-another-key-another!".getBytes());
        when(keys.getObject()).thenReturn(k);
        UnsubscribeTokens tokens = new UnsubscribeTokens(keys);
        String t = tokens.issue(42L, PreferenceKey.MARKETING_EMAIL);
        assertThat(tokens.verify(t)).contains(new UnsubscribeTokens.Parsed(42L, PreferenceKey.MARKETING_EMAIL));
        assertThat(tokens.verify(t.replace("42.m.", "43.m."))).isEqualTo(Optional.empty());
        assertThat(tokens.verify(t.replace(".m.", ".r."))).as("不能改退订项").isEmpty();
        assertThat(tokens.verify("x")).isEmpty();
        // 雪花 id 是 19 位
        String snowflake = tokens.issue(7392048123456789012L, PreferenceKey.MARKETING_EMAIL);
        assertThat(tokens.verify(snowflake)).isPresent();
        assertThat(tokens.verify("9999999999999999999.m.a")).as("超出 long").isEmpty();
        assertThat(tokens.verify(null)).isEmpty();
        assertThat(tokens.verify("99999999999999999999.m.a")).isEmpty();
    }
}
