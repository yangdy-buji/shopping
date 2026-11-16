package com.yuanyuan.web.admin.auth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.yuanyuan.common.BizException;
import com.yuanyuan.common.CommonError;
import com.yuanyuan.user.api.PassportApi;
import com.yuanyuan.user.api.PassportApi.PassportMember;
import com.yuanyuan.user.api.PassportProperties;
import com.yuanyuan.user.api.StaffAuthProperties;
import com.yuanyuan.user.api.StaffAuthProperties.StaffMode;
import com.yuanyuan.user.api.StaffDirectoryApi;
import com.yuanyuan.user.api.StaffSessionRevoker;
import com.yuanyuan.user.api.UserError;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.InOrder;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;

/** 事件接收：LOCAL 模式 404 且不访问 Passport（Review Focus 4）；处理失败不删会话、释放去重键；处理成功后才延长去重。 */
class PassportEventControllerTest {

    final PassportOidc oidc = mock(PassportOidc.class);
    final StaffDirectoryApi directory = mock(StaffDirectoryApi.class);
    final PassportApi members = mock(PassportApi.class);
    final StaffSessionRevoker revoker = mock(StaffSessionRevoker.class);
    final StringRedisTemplate redis = mock(StringRedisTemplate.class);

    @SuppressWarnings("unchecked")
    final ValueOperations<String, String> ops = mock(ValueOperations.class);

    final PassportProperties passport = new PassportProperties(null, null, null, null, null, null, false, "shopping");

    PassportEventController controller(StaffMode mode) {
        return new PassportEventController(
                oidc,
                directory,
                members,
                revoker,
                redis,
                new StaffAuthProperties(mode, new StaffAuthProperties.BreakGlass()),
                passport);
    }

    @BeforeEach
    void redis() {
        when(redis.opsForValue()).thenReturn(ops);
        when(ops.setIfAbsent(anyString(), anyString(), any(Duration.class))).thenReturn(true);
    }

    void event(String jti, String sub) throws Exception {
        when(oidc.verifyEvent("x.y.z"))
                .thenReturn(new PassportOidc.SecurityEvent(
                        jti, sub, "member-changed", "shopping", "platform", "SUSPENDED", true, null));
        when(directory.findBySubject(sub)).thenReturn(Optional.of(new StaffDirectoryApi.Staff(7L, "ACTIVE", "S")));
    }

    static PassportMember member(String sub, String status) {
        return new PassportMember(sub, "u", "u@x.test", "U", true, status, "7", List.of(), Instant.now());
    }

    int receive() {
        return controller(StaffMode.PASSPORT).receive("x.y.z").getStatusCode().value();
    }

    @Test
    void eventsAre404InLocalMode() {
        assertThatThrownBy(() -> controller(StaffMode.LOCAL).receive("x.y.z"))
                .isInstanceOfSatisfying(
                        BizException.class, e -> assertThat(e.errorCode()).isEqualTo(CommonError.COMMON_NOT_FOUND));
        verifyNoInteractions(oidc, directory, members, revoker);
    }

    @Test
    void failedUpdateDoesNotRevokeAndReleasesTheJti() throws Exception {
        event("j-1", "sub-1");
        when(members.member("sub-1")).thenReturn(Optional.of(member("sub-1", "SUSPENDED")));
        when(directory.applyMember(any())).thenThrow(new IllegalStateException("commit"));

        assertThat(receive()).isEqualTo(500);
        verify(revoker, never()).revoke(anyLong());
        verify(ops).setIfAbsent(eq("admin-passport-set:j-1"), anyString(), eq(Duration.ofMinutes(5)));
        verify(redis).delete("admin-passport-set:j-1");
        verify(ops, never()).set(anyString(), anyString(), any(Duration.class));
    }

    @Test
    void appliesTheRefetchedMemberThenRevokesAndExtendsDedupe() throws Exception {
        event("j-2", "sub-2");
        PassportMember fresh = member("sub-2", "ACTIVE");
        when(members.member("sub-2")).thenReturn(Optional.of(fresh));
        when(directory.applyMember(fresh)).thenReturn(new StaffDirectoryApi.Change(7L, false, "ACTIVE"));

        assertThat(receive()).isEqualTo(202);
        InOrder order = inOrder(directory, revoker, ops);
        order.verify(directory).applyMember(fresh);
        order.verify(revoker).revoke(7L);
        // 删会话之后记下新的角色指纹（I7）：对账不会再为同一变更重复删会话
        order.verify(directory).acknowledgeAccess(fresh);
        order.verify(ops).set("admin-passport-set:j-2", "done", Duration.ofHours(48));
        // 载荷里的 SUSPENDED 不被采用
        verify(directory, never())
                .applyStatus(anyString(), org.mockito.ArgumentMatchers.anyBoolean(), anyString(), any());
    }

    @Test
    void notAMemberAnymoreDisables() throws Exception {
        event("j-3", "sub-3");
        when(members.member("sub-3")).thenReturn(Optional.empty());
        when(directory.applyStatus("sub-3", false, "NOT_MEMBER", null))
                .thenReturn(Optional.of(new StaffDirectoryApi.Change(7L, true, "DISABLED")));

        assertThat(receive()).isEqualTo(202);
        verify(revoker).revoke(7L);
    }

    @Test
    void profileConflictFallsBackToStatusOnly() throws Exception {
        event("j-4", "sub-4");
        PassportMember fresh = member("sub-4", "SUSPENDED");
        when(members.member("sub-4")).thenReturn(Optional.of(fresh));
        when(directory.applyMember(fresh)).thenThrow(new BizException(UserError.USER_STAFF_SUBJECT_CONFLICT));
        when(directory.applyStatus("sub-4", true, "SUSPENDED", "7"))
                .thenReturn(Optional.of(new StaffDirectoryApi.Change(7L, true, "DISABLED")));

        assertThat(receive()).isEqualTo(202);
        verify(revoker).revoke(7L);
        verify(directory).acknowledgeAccess(fresh);
    }

    @Test
    void passportUnreachableIs500() throws Exception {
        event("j-5", "sub-5");
        when(members.member("sub-5")).thenThrow(new PassportApi.PassportCallException(0, "unavailable", null, null));

        assertThat(receive()).isEqualTo(500);
        verify(revoker, never()).revoke(anyLong());
        verify(redis).delete("admin-passport-set:j-5");
    }

    @Test
    void unknownSubjectDoesNotCallPassport() throws Exception {
        event("j-6", "sub-6");
        when(directory.findBySubject("sub-6")).thenReturn(Optional.empty());

        assertThat(receive()).isEqualTo(202);
        verifyNoInteractions(members, revoker);
    }
}
