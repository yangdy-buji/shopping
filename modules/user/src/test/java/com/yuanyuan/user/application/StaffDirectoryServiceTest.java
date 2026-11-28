package com.yuanyuan.user.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.yuanyuan.user.api.AuditApi;
import com.yuanyuan.user.api.PassportApi;
import com.yuanyuan.user.api.PassportApi.PassportMember;
import com.yuanyuan.user.api.StaffDirectoryApi.Change;
import com.yuanyuan.user.infrastructure.AdminAccountMapper;
import com.yuanyuan.user.infrastructure.AdminAccountRow;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.dao.CannotAcquireLockException;
import org.springframework.transaction.PlatformTransactionManager;

/** 影子账号目录的纯逻辑（集成场景见 app StaffDirectoryIntegrationTest）。 */
class StaffDirectoryServiceTest {

    final AdminAccountMapper accounts = mock(AdminAccountMapper.class);
    final PassportApi passport = mock(PassportApi.class);
    final StaffDirectoryService service = new StaffDirectoryService(
            accounts,
            passport,
            mock(AuditApi.class),
            Clock.fixed(Instant.parse("2026-11-15T00:00:00Z"), ZoneOffset.UTC),
            mock(PlatformTransactionManager.class));

    @Test
    void displayNameTruncatesByCodePointsNotUtf16Units() {
        String emoji = "😀"; // 一个码点、两个 UTF-16 单元
        String name = "a".repeat(63) + emoji + "tail";
        String shown = StaffDirectoryService.displayName(name, "x@y.test");
        assertThat(shown.codePointCount(0, shown.length())).isEqualTo(64);
        assertThat(shown).endsWith(emoji);

        String exact = emoji.repeat(64);
        assertThat(StaffDirectoryService.displayName(exact, "x@y.test")).isEqualTo(exact);
        assertThat(StaffDirectoryService.displayName("  ", "jane@y.test")).isEqualTo("jane");
    }

    @Test
    void applyMemberRetriesOnceOnLockConflict() {
        AdminAccountRow row = new AdminAccountRow();
        row.id = 42L;
        row.idpSubject = "sub-12345678";
        row.loginEmail = "a@x.test";
        row.name = "A";
        row.status = "ACTIVE";
        when(accounts.selectBySubject("sub-12345678"))
                .thenThrow(new CannotAcquireLockException("deadlock"))
                .thenReturn(row);

        Change c = service.applyMember(member());

        assertThat(c).isEqualTo(new Change(42L, false, "ACTIVE"));
        verify(accounts, times(2)).selectBySubject("sub-12345678");
    }

    @Test
    void applyMemberGivesUpAfterSecondLockConflict() {
        when(accounts.selectBySubject(any())).thenThrow(new CannotAcquireLockException("deadlock"));

        assertThatThrownBy(() -> service.applyMember(member())).isInstanceOf(CannotAcquireLockException.class);
        verify(accounts, times(2)).selectBySubject("sub-12345678");
    }

    @Test
    void applyStatusWithoutShadowCreatesNothing() {
        assertThat(service.applyStatus("sub-unknown1", true, "ACTIVE", null)).isEmpty();
        verify(accounts, never()).insert(any(AdminAccountRow.class));
        verify(accounts, never()).linkSubject(org.mockito.ArgumentMatchers.anyLong(), anyString(), any());
        verify(accounts, never()).updateStatusBySubject(anyString(), anyString(), any());
    }

    @Test
    void applyStatusWritesOnlyTheStatus() {
        AdminAccountRow row = new AdminAccountRow();
        row.id = 42L;
        row.idpSubject = "sub-12345678";
        row.loginEmail = "a@x.test";
        row.name = "A";
        row.status = "ACTIVE";
        when(accounts.selectBySubject("sub-12345678")).thenReturn(row);

        assertThat(service.applyStatus("sub-12345678", true, "SUSPENDED", null))
                .contains(new Change(42L, true, "DISABLED"));
        verify(accounts)
                .updateStatusBySubject(
                        org.mockito.ArgumentMatchers.eq("sub-12345678"),
                        org.mockito.ArgumentMatchers.eq("DISABLED"),
                        any());
        verify(accounts, never()).updateFromPassport(anyString(), anyString(), anyString(), anyString(), any());

        // 状态未变：不写库，仍返回账号（调用方照样删会话）
        row.status = "DISABLED";
        assertThat(service.applyStatus("sub-12345678", false, "ACTIVE", null))
                .contains(new Change(42L, false, "DISABLED"));
        verify(accounts, times(1)).updateStatusBySubject(anyString(), anyString(), any());
    }

    static PassportMember member() {
        return new PassportMember("sub-12345678", "a", "a@x.test", "A", true, "ACTIVE", "42", List.of(), Instant.now());
    }

    /** 变更 5-#788：登录写权限快照（去重排序、去空白）；null 不写；acknowledge 角色变化后置空数组。 */
    @Test
    void permissionSnapshotIsRecordedOnLoginAndClearedWhenAccessChanges() {
        service.recordPermissions(
                "sub-1",
                java.util.Arrays.asList("trade:order:read", " b2b:opportunity ", "", null, "trade:order:read"));
        org.mockito.Mockito.verify(accounts)
                .updatePermissionSnapshot(
                        org.mockito.ArgumentMatchers.eq("sub-1"),
                        org.mockito.ArgumentMatchers.eq("[\"b2b:opportunity\",\"trade:order:read\"]"),
                        org.mockito.ArgumentMatchers.any());

        org.mockito.Mockito.clearInvocations(accounts);
        service.recordPermissions("sub-1", null);
        org.mockito.Mockito.verify(accounts, org.mockito.Mockito.never())
                .updatePermissionSnapshot(
                        org.mockito.ArgumentMatchers.any(),
                        org.mockito.ArgumentMatchers.any(),
                        org.mockito.ArgumentMatchers.any());

        service.acknowledgeAccess(new PassportApi.PassportMember(
                "sub-1", "u", "u@example.test", "U", true, "ACTIVE", "7", java.util.List.of("ops"), Instant.EPOCH));
        org.mockito.Mockito.verify(accounts)
                .updatePermissionSnapshot(
                        org.mockito.ArgumentMatchers.eq("sub-1"),
                        org.mockito.ArgumentMatchers.eq(StaffDirectoryService.SNAPSHOT_PENDING_RELOGIN),
                        org.mockito.ArgumentMatchers.any());
    }
}
