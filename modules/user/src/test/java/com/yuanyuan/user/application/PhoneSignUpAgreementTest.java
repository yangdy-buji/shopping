package com.yuanyuan.user.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.yuanyuan.common.BizException;
import com.yuanyuan.events.user.UserRegistered;
import com.yuanyuan.user.api.AuthApi;
import com.yuanyuan.user.api.UserError;
import com.yuanyuan.user.infrastructure.ConsentRecordMapper;
import com.yuanyuan.user.infrastructure.ConsentRecordRow;
import com.yuanyuan.user.infrastructure.ConsentStateMapper;
import com.yuanyuan.user.infrastructure.UserIdentityMapper;
import com.yuanyuan.user.infrastructure.UserMapper;
import com.yuanyuan.user.infrastructure.UserRow;
import com.yuanyuan.user.infrastructure.UserWechatOpenidMapper;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.context.ApplicationEventPublisher;

/**
 * 手机号验证码注册的注册同意（中国站 cn-#63）：站点要求勾选时，没勾选的不消耗验证码、不建账号；勾选了的建账号并留证（条款与隐私政策带渠道，另记一条
 * MINIMUM_AGE）。
 */
class PhoneSignUpAgreementTest {

    static final String PHONE = "+8613800138000";

    static AuthApi.VerifyPhoneOtpCommand cmd(Boolean accepted, String channel) {
        return new AuthApi.VerifyPhoneOtpCommand(
                11L, PHONE, "123456", "t1", "p1", "1.1.1.1", "ua", null, accepted, channel);
    }

    static UserRow user(long id) {
        UserRow u = new UserRow();
        u.id = id;
        u.phone = PHONE;
        u.status = "NORMAL";
        u.accountStatus = "ACTIVE";
        return u;
    }

    @Nested
    class AuthServiceVerifyPhoneOtp {

        final OtpService otp = mock(OtpService.class);
        final UserAccounts accounts = mock(UserAccounts.class);
        final RiskGate risk = mock(RiskGate.class);

        AuthService service(boolean agreementRequired) {
            return new AuthService(
                    otp,
                    accounts,
                    mock(UserIdentityMapper.class),
                    mock(LoginSessions.class),
                    mock(AdminCredentials.class),
                    mock(BreakGlassPolicy.class),
                    null,
                    null,
                    risk,
                    mock(PhonePrecheck.class),
                    new LoginMethods(List.of("phone-otp"), agreementRequired),
                    Clock.systemUTC());
        }

        @Test
        void newPhoneWithoutTheAgreementIsRefusedBeforeTheCodeIsSpent() {
            AuthService svc = service(true);

            assertThatThrownBy(() -> svc.verifyPhoneOtp(cmd(null, "miniprogram")))
                    .isInstanceOfSatisfying(
                            BizException.class,
                            e -> assertThat(e.code()).isEqualTo(UserError.AUTH_SIGNUP_AGREEMENT_REQUIRED.code()));
            assertThatThrownBy(() -> svc.verifyPhoneOtp(cmd(false, "miniprogram")))
                    .isInstanceOf(BizException.class);

            verify(otp, never()).verifySms(anyLong(), anyString(), anyString(), anyString());
            verify(risk, never()).require(any(), any());
            verify(accounts, never()).registerByPhone(any(), any(), any(), any(), any(), any(), any());
        }

        @Test
        void newPhoneWithTheAgreementRegistersWithTheAgeConfirmationAndChannel() {
            when(accounts.registerByPhone(any(), any(), any(), any(), any(), any(), any()))
                    .thenReturn(user(42));
            AuthService svc = service(true);

            AuthApi.BuyerLoginResult r = svc.verifyPhoneOtp(cmd(true, "miniprogram"));

            assertThat(r.userId()).isEqualTo(42L);
            assertThat(r.newlyRegistered()).isTrue();
            verify(risk).require(any(), isNull());
            verify(otp).verifySms(11L, PHONE, "LOGIN", "123456");
            verify(accounts)
                    .registerByPhone(
                            PHONE,
                            UserAccounts.SOURCE_SMS,
                            "t1",
                            "p1",
                            "1.1.1.1",
                            "ua",
                            new UserAccounts.SignUpAgreement(true, "miniprogram"));
        }

        @Test
        void siteWithoutTheRequirementRegistersWithoutAgreementEvidence() {
            when(accounts.registerByPhone(any(), any(), any(), any(), any(), any(), any()))
                    .thenReturn(user(43));

            AuthApi.BuyerLoginResult r = service(false).verifyPhoneOtp(cmd(null, "web"));

            assertThat(r.newlyRegistered()).isTrue();
            verify(accounts)
                    .registerByPhone(eq(PHONE), eq(UserAccounts.SOURCE_SMS), any(), any(), any(), any(), isNull());
        }

        @Test
        void existingAccountLogsInWithoutTheAgreement() {
            UserRow existing = user(7);
            when(accounts.findByPhone(PHONE)).thenReturn(existing);

            AuthApi.BuyerLoginResult r = service(true).verifyPhoneOtp(cmd(null, "h5"));

            assertThat(r.userId()).isEqualTo(7L);
            assertThat(r.newlyRegistered()).isFalse();
            verify(risk, never()).require(any(), any());
            verify(accounts).markLogin(existing, false);
            verify(accounts, never()).registerByPhone(any(), any(), any(), any(), any(), any(), any());
        }

        @Test
        void agreementEvidenceOnlyWhenTicked() {
            assertThat(AuthService.agreement(true, "app")).isEqualTo(new UserAccounts.SignUpAgreement(true, "app"));
            assertThat(AuthService.agreement(false, "app")).isNull();
            assertThat(AuthService.agreement(null, "app")).isNull();
        }
    }

    @Nested
    class UserAccountsRegisterByPhone {

        final UserMapper users = mock(UserMapper.class);
        final ConsentRecordMapper records = mock(ConsentRecordMapper.class);
        final ConsentStateMapper states = mock(ConsentStateMapper.class);
        final ApplicationEventPublisher events = mock(ApplicationEventPublisher.class);
        final UserAccounts accounts = new UserAccounts(
                users,
                mock(UserIdentityMapper.class),
                mock(UserWechatOpenidMapper.class),
                records,
                states,
                events,
                Clock.fixed(Instant.parse("2026-12-13T00:00:00Z"), ZoneOffset.UTC),
                mock(InviteOnlyGate.class));

        UserAccountsRegisterByPhone() {
            doAnswer(inv -> {
                        ((UserRow) inv.getArgument(0)).id = 99L;
                        return 1;
                    })
                    .when(users)
                    .insert(any(UserRow.class));
        }

        List<ConsentRecordRow> insertedRecords(int count) {
            ArgumentCaptor<ConsentRecordRow> rows = ArgumentCaptor.forClass(ConsentRecordRow.class);
            verify(records, times(count)).insert(rows.capture());
            return rows.getAllValues();
        }

        @Test
        void tickedAgreementRecordsChannelAndMinimumAgeEvidence() {
            UserRow u = accounts.registerByPhone(
                    PHONE,
                    UserAccounts.SOURCE_WECHAT,
                    "t1",
                    "p1",
                    "1.1.1.1",
                    "ua",
                    new UserAccounts.SignUpAgreement(true, "miniprogram"));

            assertThat(u.id).isEqualTo(99L);
            assertThat(u.phone).isEqualTo(PHONE);
            assertThat(u.registerSource).isEqualTo(UserAccounts.SOURCE_WECHAT);
            List<ConsentRecordRow> rows = insertedRecords(4);
            assertThat(rows)
                    .extracting(r -> r.purpose, r -> r.status, r -> r.channel, r -> r.subjectId)
                    .containsExactly(
                            org.assertj.core.groups.Tuple.tuple("TERMS", "GRANTED", "miniprogram", "99"),
                            org.assertj.core.groups.Tuple.tuple("PRIVACY_POLICY", "GRANTED", "miniprogram", "99"),
                            org.assertj.core.groups.Tuple.tuple("MARKETING_SMS", "DENIED", "miniprogram", "99"),
                            org.assertj.core.groups.Tuple.tuple("MINIMUM_AGE", "GRANTED", "miniprogram", "99"));
            assertThat(rows.get(3).textVersion).isEqualTo("p1");
            assertThat(rows.get(3).source).isEqualTo("SIGN_UP");
            // 年龄确认只留证据：不进 consent_state
            verify(states, times(3)).upsert(eq("USER"), eq("99"), anyString(), anyString(), anyString(), any());
            verify(states, never()).upsert(any(), any(), eq("MINIMUM_AGE"), any(), any(), any());
            ArgumentCaptor<Object> published = ArgumentCaptor.forClass(Object.class);
            verify(events, times(4)).publishEvent(published.capture());
            assertThat(published.getAllValues())
                    .filteredOn(e -> e instanceof UserRegistered)
                    .singleElement()
                    .satisfies(e -> assertThat(((UserRegistered) e).userId()).isEqualTo(99L));
        }

        @Test
        void withoutAgreementNoChannelAndNoAgeEvidence() {
            accounts.registerByPhone(PHONE, "t1", "p1", "1.1.1.1", "ua");

            List<ConsentRecordRow> rows = insertedRecords(3);
            assertThat(rows).extracting(r -> r.purpose).containsExactly("TERMS", "PRIVACY_POLICY", "MARKETING_SMS");
            assertThat(rows).allSatisfy(r -> assertThat(r.channel).isNull());
            assertThat(rows.get(0).subjectId).isEqualTo("99");
        }

        @Test
        void emailSignUpKeepsRecordingConsentWithoutChannel() {
            accounts.register("a@example.com", true, "EMAIL", "t1", "p1", true, "1.1.1.1", "ua");

            List<ConsentRecordRow> rows = insertedRecords(3);
            assertThat(rows)
                    .extracting(r -> r.purpose, r -> r.status)
                    .containsExactly(
                            org.assertj.core.groups.Tuple.tuple("TERMS", "GRANTED"),
                            org.assertj.core.groups.Tuple.tuple("PRIVACY_POLICY", "GRANTED"),
                            org.assertj.core.groups.Tuple.tuple("MARKETING_EMAIL", "GRANTED"));
            assertThat(rows).allSatisfy(r -> assertThat(r.channel).isNull());
        }
    }
}
