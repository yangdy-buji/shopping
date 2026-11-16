package com.yuanyuan.user.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.baomidou.mybatisplus.core.conditions.Wrapper;
import com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper;
import com.yuanyuan.common.BizException;
import com.yuanyuan.common.crypto.SecretCipher;
import com.yuanyuan.user.api.AuthApi.AdminLoginCommand;
import com.yuanyuan.user.api.StaffAuthProperties;
import com.yuanyuan.user.api.StaffAuthProperties.StaffMode;
import com.yuanyuan.user.domain.Totp;
import com.yuanyuan.user.infrastructure.AdminAccountMapper;
import com.yuanyuan.user.infrastructure.AdminAccountRow;
import com.yuanyuan.user.infrastructure.PasswordHasher;
import com.yuanyuan.user.infrastructure.RedisRateLimiter;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

/**
 * 回归：员工登录 / 绑定 / 改密不得整行 updateById 回写（Argon2 比对期间管理员停用或重置凭证，整行回写会把旧 status、旧密码哈希与 TOTP
 * 密钥写回，停用与重置失效）。只允许按列的条件更新。
 */
class AdminCredentialsTest {

    static final Instant NOW = Instant.parse("2026-11-09T00:00:00Z");

    final AdminAccountMapper accounts = mock(AdminAccountMapper.class);
    final PasswordHasher passwords = mock(PasswordHasher.class);
    final SecretCipher cipher = mock(SecretCipher.class);
    final RedisRateLimiter limiter = mock(RedisRateLimiter.class);
    final AdminPermissions permissions = mock(AdminPermissions.class);
    final List<String> sqlSets = new ArrayList<>();
    final StaffAuthProperties.BreakGlass breakGlassSwitch = new StaffAuthProperties.BreakGlass();
    AdminCredentials credentials;
    String secret;

    @BeforeEach
    void setUp() {
        credentials = credentials(StaffMode.LOCAL);
        secret = Totp.newSecret();
        when(limiter.withinLimit(anyString(), org.mockito.ArgumentMatchers.anyInt(), any()))
                .thenReturn(true);
        when(limiter.tryAcquireCooldown(anyString(), any())).thenReturn(true);
        when(passwords.matches(anyString(), anyString())).thenReturn(true);
        when(passwords.hash(anyString())).thenReturn("new-hash");
        when(cipher.decrypt(any())).thenReturn(secret.getBytes(StandardCharsets.UTF_8));
        when(permissions.resolve(org.mockito.ArgumentMatchers.anyLong())).thenReturn(Set.of("*"));
        when(accounts.update(isNull(), any())).thenAnswer(inv -> {
            Wrapper<?> w = inv.getArgument(1);
            sqlSets.add(w.getSqlSet());
            return 1;
        });
    }

    private AdminCredentials credentials(StaffMode mode) {
        Clock clock = Clock.fixed(NOW, ZoneOffset.UTC);
        BreakGlassPolicy policy =
                new BreakGlassPolicy(new StaffAuthProperties(mode, breakGlassSwitch), accounts, null, null, clock);
        return new AdminCredentials(accounts, passwords, cipher, limiter, permissions, policy, clock);
    }

    private AdminAccountRow active() {
        AdminAccountRow a = new AdminAccountRow();
        a.id = 7L;
        a.loginEmail = "ops@example.com";
        a.passwordHash = "old-hash";
        a.mfaSecretEnc = new byte[] {1};
        a.status = "ACTIVE";
        a.version = 3;
        return a;
    }

    @Test
    void successfulLoginOnlyTouchesLastLoginAt() {
        when(accounts.selectOne(any())).thenReturn(active());
        String code = Totp.code(secret, Totp.stepAt(NOW.getEpochSecond()));

        var result = credentials.login(new AdminLoginCommand("ops@example.com", "pw-1234567890", code, "1.2.3.4"));

        assertThat(result.status()).isEqualTo("LOGGED_IN");
        verify(accounts, never()).updateById(any(AdminAccountRow.class));
        assertThat(sqlSets).singleElement().satisfies(set -> {
            assertThat(set).contains("last_login_at");
            assertThat(set).doesNotContain("status", "password_hash", "mfa_secret_enc");
        });
    }

    @Test
    void loginFailsWhenAccountWasDisabledDuringPasswordCheck() {
        when(accounts.selectOne(any())).thenReturn(active());
        doReturn(0).when(accounts).update(isNull(), any());
        String code = Totp.code(secret, Totp.stepAt(NOW.getEpochSecond()));

        assertThatThrownBy(() ->
                        credentials.login(new AdminLoginCommand("ops@example.com", "pw-1234567890", code, "1.2.3.4")))
                .extracting("code")
                .isEqualTo("AUTH_LOGIN_FAILED");
    }

    @Test
    void changePasswordIsConditionalOnTheHashThatWasVerified() {
        when(accounts.selectById(7L)).thenReturn(active());
        ArgumentCaptor<UpdateWrapper<AdminAccountRow>> captor = captor();

        credentials.changePassword(7L, "old-password-123", "new-password-123");

        verify(accounts, never()).updateById(any(AdminAccountRow.class));
        verify(accounts).update(isNull(), captor.capture());
        assertThat(captor.getValue().getSqlSegment()).contains("password_hash");
        assertThat(captor.getValue().getSqlSet()).doesNotContain("status", "mfa_secret_enc");
    }

    @Test
    void changePasswordFailsWhenCredentialsWereResetMeanwhile() {
        when(accounts.selectById(7L)).thenReturn(active());
        doReturn(0).when(accounts).update(isNull(), any());

        assertThatThrownBy(() -> credentials.changePassword(7L, "old-password-123", "new-password-123"))
                .isInstanceOf(BizException.class)
                .extracting("code")
                .isEqualTo("AUTH_LOGIN_FAILED");
    }

    @Test
    void localModeTreatsBreakGlassAccountsLikeAnyOther() {
        AdminAccountRow a = active();
        a.breakGlass = true;
        breakGlassSwitch.setEnabled(true);
        when(accounts.selectOne(any())).thenReturn(a);
        String code = Totp.code(secret, Totp.stepAt(NOW.getEpochSecond()));

        var result = credentials.login(new AdminLoginCommand("ops@example.com", "pw-1234567890", code, "1.2.3.4"));

        assertThat(result.status()).isEqualTo("LOGGED_IN");
        assertThat(result.breakGlass()).isFalse();
    }

    @Test
    void passportModeRejectsNonBreakGlassAccountsLikeAWrongPassword() {
        breakGlassSwitch.setEnabled(true);
        AdminCredentials passport = credentials(StaffMode.PASSPORT);
        AdminAccountRow unenrolled = active();
        unenrolled.mfaSecretEnc = null;
        when(accounts.selectOne(any())).thenReturn(unenrolled);

        // 未绑定 TOTP 的普通账号也不拿到绑定令牌
        assertThatThrownBy(() -> passport.login(new AdminLoginCommand("ops@example.com", "pw-1234567890", null, null)))
                .extracting("code")
                .isEqualTo("AUTH_LOGIN_FAILED");
        verify(limiter, never()).redis();
    }

    @Test
    void passportModeFlagsBreakGlassLoginOnlyWhenSwitchIsOn() {
        AdminAccountRow a = active();
        a.breakGlass = true;
        when(accounts.selectOne(any())).thenReturn(a);
        AdminCredentials passport = credentials(StaffMode.PASSPORT);
        String code = Totp.code(secret, Totp.stepAt(NOW.getEpochSecond()));

        assertThatThrownBy(() -> passport.login(new AdminLoginCommand("ops@example.com", "pw-1234567890", code, null)))
                .extracting("code")
                .isEqualTo("AUTH_LOGIN_FAILED");

        breakGlassSwitch.setEnabled(true);
        var result = passport.login(new AdminLoginCommand("ops@example.com", "pw-1234567890", code, null));
        assertThat(result.status()).isEqualTo("LOGGED_IN");
        assertThat(result.breakGlass()).isTrue();
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    private static ArgumentCaptor<UpdateWrapper<AdminAccountRow>> captor() {
        return (ArgumentCaptor) ArgumentCaptor.forClass(UpdateWrapper.class);
    }

    @Test
    void enrollIsRejectedForOrdinaryAccountInPassportMode() {
        AdminCredentials passport = credentials(StaffMode.PASSPORT);
        org.springframework.data.redis.core.StringRedisTemplate redis =
                mock(org.springframework.data.redis.core.StringRedisTemplate.class);
        @SuppressWarnings("unchecked")
        org.springframework.data.redis.core.ValueOperations<String, String> ops =
                mock(org.springframework.data.redis.core.ValueOperations.class);
        when(limiter.redis()).thenReturn(redis);
        when(redis.opsForValue()).thenReturn(ops);
        when(ops.getAndDelete(anyString())).thenReturn("7:" + secret);
        when(accounts.selectById(7L)).thenReturn(active());
        String code = Totp.code(secret, Totp.stepAt(NOW.getEpochSecond()));

        assertThatThrownBy(() -> passport.enroll("token", code))
                .isInstanceOf(BizException.class)
                .extracting("code")
                .isEqualTo("AUTH_LOGIN_FAILED");
        verify(accounts, never()).update(isNull(), any());
    }
}
