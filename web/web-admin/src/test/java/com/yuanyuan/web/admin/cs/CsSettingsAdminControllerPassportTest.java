package com.yuanyuan.web.admin.cs;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.yuanyuan.common.BizException;
import com.yuanyuan.common.PageResult;
import com.yuanyuan.cs.api.CsSettingsApi;
import com.yuanyuan.cs.api.OpsCaseApi;
import com.yuanyuan.user.api.AdminAccountApi;
import com.yuanyuan.user.api.AuditApi;
import com.yuanyuan.user.api.PassportApi;
import com.yuanyuan.user.api.PassportApi.PassportCallException;
import com.yuanyuan.user.api.PassportApi.PassportMember;
import com.yuanyuan.user.api.StaffAuthProperties;
import com.yuanyuan.user.api.StaffAuthProperties.StaffMode;
import com.yuanyuan.user.api.StaffDirectoryApi;
import com.yuanyuan.user.api.StaffDirectoryApi.Change;
import com.yuanyuan.user.api.StaffSessionRevoker;
import com.yuanyuan.user.api.UserError;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.support.TransactionTemplate;

/** PASSPORT 模式下可分派坐席取自 Passport 成员（cs:case，含 * 持有者，Passport 侧过滤）并映射到影子账号。 */
class CsSettingsAdminControllerPassportTest {

    final PassportApi passport = mock(PassportApi.class);
    final StaffDirectoryApi directory = mock(StaffDirectoryApi.class);
    final AdminAccountApi accounts = mock(AdminAccountApi.class);
    final StaffSessionRevoker revoker = mock(StaffSessionRevoker.class);

    CsSettingsAdminController controller(StaffMode mode) {
        return new CsSettingsAdminController(
                mock(CsSettingsApi.class),
                mock(OpsCaseApi.class),
                accounts,
                mock(AuditApi.class),
                mock(TransactionTemplate.class),
                new StaffAuthProperties(mode, new StaffAuthProperties.BreakGlass()),
                passport,
                directory,
                revoker);
    }

    static PassportMember member(int i) {
        return new PassportMember(
                "sub-" + i, "u" + i, "u" + i + "@x.test", "Agent " + i, true, "ACTIVE", null, List.of("cs"), null);
    }

    void shadow(PassportMember m, long id, String status) {
        when(directory.applyMember(m)).thenReturn(new Change(id, false, status));
    }

    @Test
    void agentsComeFromPassportIncludingStarHolders() {
        PassportMember csAgent = member(1);
        PassportMember admin =
                new PassportMember("sub-2", "root", "root@x.test", "Root", true, "ACTIVE", "7", List.of("admin"), null);
        when(passport.members(any(), eq("cs:case"), eq("ACTIVE"), eq(0), anyInt()))
                .thenReturn(new PassportApi.Page<>(List.of(csAgent, admin), 0, 500, 2));
        shadow(csAgent, 11, "ACTIVE");
        shadow(admin, 7, "ACTIVE");

        var staff = controller(StaffMode.PASSPORT).agents();

        assertThat(staff)
                .extracting(CsSettingsAdminController.CsStaffOption::staffId)
                .containsExactly("11", "7");
        assertThat(staff.get(0).name()).isEqualTo("Agent 1");
        verifyNoInteractions(accounts);
    }

    @Test
    void moreThanHundredAgentsListed() {
        int total = 130;
        List<PassportMember> all = new ArrayList<>();
        for (int i = 0; i < total; i++) {
            PassportMember m = member(i);
            all.add(m);
            shadow(m, 1000 + i, "ACTIVE");
        }
        // 每页 100：验证翻页取全，而不是只取第一页
        when(passport.members(any(), eq("cs:case"), eq("ACTIVE"), eq(0), anyInt()))
                .thenReturn(new PassportApi.Page<>(all.subList(0, 100), 0, 100, total));
        when(passport.members(any(), eq("cs:case"), eq("ACTIVE"), eq(1), anyInt()))
                .thenReturn(new PassportApi.Page<>(all.subList(100, total), 1, 100, total));

        assertThat(controller(StaffMode.PASSPORT).agents()).hasSize(total);
    }

    @Test
    void suspendedInPassportNotListed() {
        PassportMember ok = member(1);
        PassportMember disabledLocally = member(2);
        PassportMember conflict = member(3);
        when(passport.members(any(), eq("cs:case"), eq("ACTIVE"), eq(0), anyInt()))
                .thenReturn(new PassportApi.Page<>(List.of(ok, disabledLocally, conflict), 0, 500, 3));
        shadow(ok, 11, "ACTIVE");
        shadow(disabledLocally, 12, "DISABLED");
        when(directory.applyMember(conflict)).thenThrow(new BizException(UserError.USER_STAFF_SUBJECT_CONFLICT));

        var staff = controller(StaffMode.PASSPORT).agents();

        assertThat(staff)
                .extracting(CsSettingsAdminController.CsStaffOption::staffId)
                .containsExactly("11");
    }

    @Test
    void disablingOrAccessChangeRevokesSessions() {
        // 这个 GET 也会同步影子账号（M1）：同步成 DISABLED、或角色指纹变化时，与对账、事件一样删会话；之后才记下新指纹
        PassportMember disabled = member(1);
        PassportMember roleChanged = member(2);
        PassportMember unchanged = member(3);
        PassportMember alreadyDisabled = member(4);
        when(passport.members(any(), eq("cs:case"), eq("ACTIVE"), eq(0), anyInt()))
                .thenReturn(
                        new PassportApi.Page<>(List.of(disabled, roleChanged, unchanged, alreadyDisabled), 0, 500, 4));
        when(directory.applyMember(disabled)).thenReturn(new Change(11, true, "DISABLED", false));
        when(directory.applyMember(roleChanged)).thenReturn(new Change(12, false, "ACTIVE", true));
        when(directory.applyMember(unchanged)).thenReturn(new Change(13, false, "ACTIVE", false));
        when(directory.applyMember(alreadyDisabled)).thenReturn(new Change(14, false, "DISABLED", false));

        var staff = controller(StaffMode.PASSPORT).agents();

        assertThat(staff)
                .extracting(CsSettingsAdminController.CsStaffOption::staffId)
                .containsExactly("12", "13");
        verify(revoker).revoke(11);
        verify(revoker).revoke(12);
        verify(revoker, never()).revoke(13);
        verify(revoker, never()).revoke(14);
        verify(directory).acknowledgeAccess(roleChanged);
        verify(directory, never()).acknowledgeAccess(unchanged);
    }

    @Test
    void failedRevokeDoesNotAcknowledgeAccess() {
        PassportMember roleChanged = member(2);
        when(passport.members(any(), eq("cs:case"), eq("ACTIVE"), eq(0), anyInt()))
                .thenReturn(new PassportApi.Page<>(List.of(roleChanged), 0, 500, 1));
        when(directory.applyMember(roleChanged)).thenReturn(new Change(12, false, "ACTIVE", true));
        org.mockito.Mockito.doThrow(new IllegalStateException("redis down"))
                .when(revoker)
                .revoke(12);

        assertThat(controller(StaffMode.PASSPORT).agents()).hasSize(1);

        verify(directory, never()).acknowledgeAccess(any());
    }

    @Test
    void passportDown503() {
        when(passport.members(any(), any(), any(), anyInt(), anyInt()))
                .thenThrow(new PassportCallException(0, "unavailable", null, null));

        assertThatThrownBy(() -> controller(StaffMode.PASSPORT).agents())
                .isInstanceOfSatisfying(BizException.class, e -> {
                    assertThat(e.errorCode()).isEqualTo(UserError.USER_PASSPORT_UNAVAILABLE);
                    assertThat(e.errorCode().category().httpStatus()).isEqualTo(503);
                });
    }

    @Test
    void localModeKeepsOriginalPathAndNeverCallsPassport() {
        when(accounts.listAccounts(any())).thenReturn(new PageResult<>(List.of(), 0, 1, 100));

        assertThat(controller(StaffMode.LOCAL).agents()).isEmpty();

        verify(accounts).listAccounts(any());
        verifyNoInteractions(passport);
        verify(directory, never()).applyMember(any());
    }
}
