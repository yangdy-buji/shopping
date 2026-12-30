package com.yuanyuan.user.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.baomidou.mybatisplus.core.conditions.Wrapper;
import com.yuanyuan.common.BizException;
import com.yuanyuan.common.CommonError;
import com.yuanyuan.common.PageQuery;
import com.yuanyuan.common.PageResult;
import com.yuanyuan.common.crypto.Hashes;
import com.yuanyuan.user.api.AuditApi;
import com.yuanyuan.user.api.BuyerAdminApi.BuyerSearchQuery;
import com.yuanyuan.user.api.BuyerAdminApi.BuyerStatusCommand;
import com.yuanyuan.user.api.BuyerApi;
import com.yuanyuan.user.api.UserError;
import com.yuanyuan.user.infrastructure.UserMapper;
import com.yuanyuan.user.infrastructure.UserRow;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * 买家封禁 / 解封（变更 iteration-5 #700–#704）：状态迁移、条件更新冲突、幂等、审计与提交后吊销会话；会话复核（#701）；
 * 改昵称（#705）。
 */
class BuyerAdminServiceTest {

    static final Instant NOW = Instant.parse("2026-11-11T00:00:00Z");
    final UserMapper users = mock(UserMapper.class);
    final AuditApi audit = mock(AuditApi.class);
    final LoginSessions sessions = mock(LoginSessions.class);
    final Clock clock = Clock.fixed(NOW, ZoneOffset.UTC);
    final BuyerAdminService service = new BuyerAdminService(users, audit, sessions, clock);

    static UserRow user(String status, int version) {
        UserRow u = new UserRow();
        u.id = 7L;
        u.email = "jane.doe@example.com";
        u.nickname = "Jane";
        u.status = status;
        u.accountStatus = "ACTIVE";
        u.registerSource = "OTP";
        u.version = version;
        u.createdAt = LocalDateTime.of(2026, 11, 1, 0, 0);
        return u;
    }

    BuyerStatusCommand cmd(String reason, Integer version) {
        return new BuyerStatusCommand("req-1", 7L, reason, version, 99L);
    }

    @Test
    void briefsMaskContactsInNicknames() {
        UserRow named = user("NORMAL", 1);
        named.avatarUrl = "https://img.example.test/assets/avatar/a.jpg";
        UserRow phone = user("NORMAL", 1);
        phone.id = 8L;
        phone.nickname = "13812345678";
        UserRow none = user("CLOSED", 1);
        none.id = 9L;
        none.nickname = null;
        when(users.selectList(any(Wrapper.class))).thenReturn(List.of(named, phone, none));
        var briefs = service.briefs(List.of(7L, 8L, 9L));
        assertThat(briefs.get(7L).nickname()).isEqualTo("Jane");
        assertThat(briefs.get(7L).avatarUrl()).isEqualTo("https://img.example.test/assets/avatar/a.jpg");
        assertThat(briefs.get(8L).nickname()).isNotBlank().doesNotContain("13812345678");
        assertThat(briefs.get(9L).nickname()).isNull();
        assertThat(briefs.get(9L).avatarUrl()).isNull();
        assertThat(service.briefs(List.of())).isEmpty();
    }

    @Test
    void banMovesNormalToBannedAuditsAndRevokesSessionsAfterCommit() {
        when(users.selectById(7L)).thenReturn(user("NORMAL", 3));
        when(users.update(isNull(), any(Wrapper.class))).thenReturn(1);
        TransactionSynchronizationManager.initSynchronization();
        try {
            var v = service.ban(cmd("  chargeback fraud ", 3));
            assertThat(v.status()).isEqualTo("BANNED");
            assertThat(v.version()).isEqualTo(4);
            assertThat(v.maskedEmail()).isEqualTo("j***@example.com");
            ArgumentCaptor<AuditApi.AuditRecordCommand> a = ArgumentCaptor.forClass(AuditApi.AuditRecordCommand.class);
            verify(audit).record(a.capture());
            assertThat(a.getValue().action()).isEqualTo("user:buyer:ban");
            assertThat(a.getValue().reason()).isEqualTo("chargeback fraud");
            assertThat(a.getValue().requestId()).isEqualTo("user:buyer:ban:req-1");
            assertThat(a.getValue().targetId()).isEqualTo("7");
            assertThat(a.getValue().detail()).containsEntry("from", "NORMAL").containsEntry("to", "BANNED");
            // 提交前不吊销
            verify(sessions, never()).revokeAll(any(), anyLong());
            List<TransactionSynchronization> syncs = TransactionSynchronizationManager.getSynchronizations();
            syncs.forEach(TransactionSynchronization::afterCommit);
            verify(sessions).revokeAll("BUYER", 7L);
        } finally {
            TransactionSynchronizationManager.clearSynchronization();
        }
    }

    @Test
    void banWithoutTransactionRevokesImmediatelyAndFrozenCanBeBanned() {
        when(users.selectById(7L)).thenReturn(user("FROZEN", 0));
        when(users.update(isNull(), any(Wrapper.class))).thenReturn(1);
        assertThat(service.ban(cmd("abuse", null)).status()).isEqualTo("BANNED");
        verify(sessions).revokeAll("BUYER", 7L);
    }

    @Test
    void banIsIdempotentAndRejectsClosedStaleOrMissingReason() {
        when(users.selectById(7L)).thenReturn(user("BANNED", 5));
        assertThat(service.ban(cmd("again", 4)).status()).isEqualTo("BANNED");
        verify(audit, never()).record(any());

        when(users.selectById(7L)).thenReturn(user("CLOSED", 5));
        assertThatThrownBy(() -> service.ban(cmd("x", null)))
                .isInstanceOfSatisfying(
                        BizException.class,
                        e -> assertThat(e.code()).isEqualTo(UserError.USER_BUYER_STATUS_CONFLICT.code()));

        // 版本冲突与状态冲突分开（UAT E31）：运营看到的版本已旧 → COMMON_CONFLICT，不发更新
        when(users.selectById(7L)).thenReturn(user("NORMAL", 5));
        assertThatThrownBy(() -> service.ban(cmd("x", 4)))
                .isInstanceOfSatisfying(
                        BizException.class, e -> assertThat(e.code()).isEqualTo(CommonError.COMMON_CONFLICT.code()));
        verify(users, never()).update(isNull(), any(Wrapper.class));
        // 读到之后被并发修改（条件更新 0 行）同样是版本冲突
        when(users.update(isNull(), any(Wrapper.class))).thenReturn(0);
        assertThatThrownBy(() -> service.ban(cmd("x", 5)))
                .isInstanceOfSatisfying(
                        BizException.class, e -> assertThat(e.code()).isEqualTo(CommonError.COMMON_CONFLICT.code()));
        // 状态不允许优先于版本判断：已注销 + 旧版本仍提示状态冲突
        when(users.selectById(7L)).thenReturn(user("CLOSED", 5));
        assertThatThrownBy(() -> service.unban(cmd("x", 4)))
                .isInstanceOfSatisfying(
                        BizException.class,
                        e -> assertThat(e.code()).isEqualTo(UserError.USER_BUYER_STATUS_CONFLICT.code()));

        assertThatThrownBy(() -> service.ban(cmd("  ", null)))
                .isInstanceOfSatisfying(
                        BizException.class,
                        e -> assertThat(e.code()).isEqualTo(UserError.USER_BAN_REASON_REQUIRED.code()));
        assertThatThrownBy(() -> service.ban(cmd("x".repeat(256), null))).isInstanceOf(BizException.class);
        assertThatThrownBy(() -> service.ban(new BuyerStatusCommand(null, 7L, "x", null, null)))
                .isInstanceOf(BizException.class);
        when(users.selectById(8L)).thenReturn(null);
        assertThatThrownBy(() -> service.ban(new BuyerStatusCommand(null, 8L, "x", null, 1L)))
                .isInstanceOf(BizException.class);
        verify(sessions, never()).revokeAll(any(), anyLong());
    }

    @Test
    void unbanReturnsToNormalOnlyFromBanned() {
        when(users.selectById(7L)).thenReturn(user("BANNED", 2));
        when(users.update(isNull(), any(Wrapper.class))).thenReturn(1);
        var v = service.unban(new BuyerStatusCommand(null, 7L, "appeal accepted", null, 99L));
        assertThat(v.status()).isEqualTo("NORMAL");
        ArgumentCaptor<AuditApi.AuditRecordCommand> a = ArgumentCaptor.forClass(AuditApi.AuditRecordCommand.class);
        verify(audit).record(a.capture());
        assertThat(a.getValue().action()).isEqualTo("user:buyer:unban");
        assertThat(a.getValue().requestId()).isNull();

        when(users.selectById(7L)).thenReturn(user("NORMAL", 3));
        assertThat(service.unban(cmd("noop", null)).status()).isEqualTo("NORMAL");
        when(users.selectById(7L)).thenReturn(user("CLOSED", 3));
        assertThatThrownBy(() -> service.unban(cmd("x", null))).isInstanceOf(BizException.class);
        verify(sessions, never()).revokeAll(any(), anyLong());
    }

    @Test
    void searchHashesEmailAndDetailListsAccountHistory() {
        when(users.selectCount(any())).thenReturn(1L);
        when(users.selectList(any())).thenReturn(List.of(user("NORMAL", 0)));
        PageResult<?> r =
                service.search(new BuyerSearchQuery(" Jane.Doe@Example.com ", null, "NORMAL"), new PageQuery(1, 20));
        assertThat(r.total()).isEqualTo(1);
        ArgumentCaptor<Wrapper<UserRow>> w = ArgumentCaptor.forClass(Wrapper.class);
        verify(users).selectCount(w.capture());
        assertThat(w.getValue().getSqlSegment()).contains("email_hash").contains("status");
        assertThat(((com.baomidou.mybatisplus.core.conditions.query.QueryWrapper<UserRow>) w.getValue())
                        .getParamNameValuePairs()
                        .values())
                .contains(Hashes.emailHash("jane.doe@example.com"));

        when(users.selectCount(any())).thenReturn(0L);
        assertThat(service.search(null, new PageQuery(1, 20)).items()).isEmpty();
        assertThatThrownBy(() -> service.search(new BuyerSearchQuery(null, null, "BOGUS"), new PageQuery(1, 20)))
                .isInstanceOf(BizException.class);

        when(users.selectById(7L)).thenReturn(user("BANNED", 1));
        when(audit.query(any(), any()))
                .thenReturn(new PageResult<>(
                        List.of(new AuditApi.AuditView(
                                1L,
                                "ADMIN",
                                99L,
                                "user:buyer:ban",
                                "USER",
                                "7",
                                java.util.Map.of(),
                                "fraud",
                                null,
                                NOW)),
                        1,
                        1,
                        20));
        var d = service.get(7L);
        assertThat(d.buyer().status()).isEqualTo("BANNED");
        assertThat(d.history()).singleElement().satisfies(h -> {
            assertThat(h.action()).isEqualTo("user:buyer:ban");
            assertThat(h.operatorId()).isEqualTo(99L);
        });
        ArgumentCaptor<AuditApi.AuditQuery> q = ArgumentCaptor.forClass(AuditApi.AuditQuery.class);
        verify(audit).query(q.capture(), any());
        assertThat(q.getValue().targetType()).isEqualTo("USER");
        assertThat(q.getValue().targetId()).isEqualTo("7");
    }

    @Test
    void refreshBuyerSessionRevokesWhenTheAccountCanNoLongerSignIn() {
        UserAccounts accounts = mock(UserAccounts.class);
        AuthService auth =
                new AuthService(null, accounts, null, sessions, null, null, null, null, null, null, null, clock);
        UserRow ok = user("NORMAL", 0);
        when(accounts.get(7L)).thenReturn(ok);
        assertThat(auth.refreshBuyerSession(7L)).isEqualTo(Optional.of("Jane"));
        verify(sessions, never()).revokeAll(any(), anyLong());

        when(accounts.get(7L)).thenReturn(user("BANNED", 1));
        assertThat(auth.refreshBuyerSession(7L)).isEmpty();
        when(accounts.get(8L)).thenReturn(null);
        assertThat(auth.refreshBuyerSession(8L)).isEmpty();
        verify(sessions).revokeAll("BUYER", 7L);
        verify(sessions).revokeAll("BUYER", 8L);
    }

    @Test
    void updateProfileValidatesNormalizesAndUsesAConditionalUpdate() {
        BuyerService buyers = new BuyerService(users, null, null, null, clock);
        when(users.selectById(7L)).thenReturn(user("NORMAL", 2));
        when(users.update(isNull(), any(Wrapper.class))).thenReturn(1);
        var v = buyers.updateProfile(7L, new BuyerApi.UpdateProfileCommand("  Jane   D. ", null));
        assertThat(v.nickname()).isEqualTo("Jane D.");
        ArgumentCaptor<Wrapper<UserRow>> w = ArgumentCaptor.forClass(Wrapper.class);
        verify(users).update(isNull(), w.capture());
        assertThat(w.getValue().getSqlSegment()).contains("version").contains("status");

        // 与当前值相同：不写库
        BuyerService again = new BuyerService(users, null, null, null, clock);
        assertThat(again.updateProfile(7L, new BuyerApi.UpdateProfileCommand("Jane", null))
                        .nickname())
                .isEqualTo("Jane");
        verify(users, org.mockito.Mockito.times(1)).update(isNull(), any(Wrapper.class));

        assertThatThrownBy(() -> buyers.updateProfile(7L, new BuyerApi.UpdateProfileCommand("  ", null)))
                .isInstanceOfSatisfying(BizException.class, e -> {
                    assertThat(e.code()).isEqualTo(UserError.USER_PROFILE_INVALID.code());
                    assertThat(e.getMessage()).isEqualTo("Please enter your name.");
                });
        when(users.update(isNull(), any(Wrapper.class))).thenReturn(0);
        assertThatThrownBy(() -> buyers.updateProfile(7L, new BuyerApi.UpdateProfileCommand("Other", null)))
                .isInstanceOf(BizException.class);
        when(users.selectById(7L)).thenReturn(user("CLOSED", 2));
        assertThatThrownBy(() -> buyers.updateProfile(7L, new BuyerApi.UpdateProfileCommand("Other", null)))
                .isInstanceOf(BizException.class);
    }
}
