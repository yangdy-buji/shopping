package com.yuanyuan.user.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.yuanyuan.common.BizException;
import com.yuanyuan.user.api.AdminAccountApi.SaveRoleCommand;
import com.yuanyuan.user.api.StaffAuthProperties;
import com.yuanyuan.user.api.StaffAuthProperties.StaffMode;
import com.yuanyuan.user.infrastructure.AdminAccountMapper;
import com.yuanyuan.user.infrastructure.AdminAccountRow;
import com.yuanyuan.user.infrastructure.AdminRoleMapper;
import com.yuanyuan.user.infrastructure.AdminRoleRow;
import com.yuanyuan.user.infrastructure.PasswordHasher;
import com.yuanyuan.user.infrastructure.RbacMapper;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Set;
import org.junit.jupiter.api.Test;

/** PASSPORT 模式下本地账号与角色写操作被拒；应急账号的本地重置例外。不依赖 Docker。 */
class AdminAccountServicePassportModeTest {

    final AdminAccountMapper accounts = mock(AdminAccountMapper.class);
    final PasswordHasher passwords = mock(PasswordHasher.class);
    final LoginSessions sessions = mock(LoginSessions.class);
    final BreakGlassPolicy breakGlass = mock(BreakGlassPolicy.class);

    private AdminAccountService service(StaffMode mode) {
        return new AdminAccountService(
                accounts,
                mock(AdminRoleMapper.class),
                mock(RbacMapper.class),
                mock(AdminPermissions.class),
                passwords,
                sessions,
                mock(com.yuanyuan.user.api.AuditApi.class),
                new StaffAuthProperties(mode, new StaffAuthProperties.BreakGlass()),
                breakGlass,
                Clock.fixed(Instant.parse("2026-11-15T00:00:00Z"), ZoneOffset.UTC));
    }

    private AdminAccountRow account(boolean breakGlass) {
        AdminAccountRow a = new AdminAccountRow();
        a.id = 7L;
        a.breakGlass = breakGlass;
        return a;
    }

    @Test
    void resetOfOrdinaryAccountIsRejectedInPassportMode() {
        when(accounts.selectById(7L)).thenReturn(account(false));

        assertThatThrownBy(() -> service(StaffMode.PASSPORT).resetCredentials(7L, 1L))
                .isInstanceOf(BizException.class)
                .extracting("code")
                .isEqualTo("USER_MANAGED_BY_PASSPORT");
        verify(accounts, never()).update(isNull(), any());
        verify(sessions, never()).revokeAll(any(), org.mockito.ArgumentMatchers.anyLong());
        verify(breakGlass, never()).notifyReset(any(), org.mockito.ArgumentMatchers.anyLong(), any());
    }

    @Test
    void resetOfBreakGlassAccountIsAllowedInPassportMode() {
        when(accounts.selectById(7L)).thenReturn(account(true));
        when(passwords.hash(any())).thenReturn("hash");

        var created = service(StaffMode.PASSPORT).resetCredentials(7L, 1L, "10.0.0.9");

        assertThat(created.accountId()).isEqualTo(7L);
        verify(accounts).update(isNull(), any());
        verify(sessions).revokeAll("ADMIN", 7L);
        // M10：重置应急账号的凭证通知 notify 邮箱
        verify(breakGlass)
                .notifyReset(
                        any(AdminAccountRow.class),
                        org.mockito.ArgumentMatchers.eq(1L),
                        org.mockito.ArgumentMatchers.eq("10.0.0.9"));
    }

    @Test
    void resetOfOrdinaryAccountInLocalModeDoesNotNotify() {
        when(accounts.selectById(7L)).thenReturn(account(false));
        when(passwords.hash(any())).thenReturn("hash");

        service(StaffMode.LOCAL).resetCredentials(7L, 1L, "10.0.0.9");

        verify(breakGlass, never()).notifyReset(any(), org.mockito.ArgumentMatchers.anyLong(), any());
    }

    @Test
    void saveRoleIsRejectedInPassportMode() {
        assertThatThrownBy(() ->
                        service(StaffMode.PASSPORT).saveRole(new SaveRoleCommand(null, "x", Set.of("order:read"), 1L)))
                .isInstanceOf(BizException.class)
                .extracting("code")
                .isEqualTo("USER_MANAGED_BY_PASSPORT");
    }

    /** 变更 5-#788：PASSPORT 模式下有快照的关联账号按快照给权限；没有快照（迁移导入）、应急账号、LOCAL 模式沿用本地角色。 */
    @Test
    void passportModeAccountViewUsesPermissionSnapshot() {
        RbacMapper rbac = mock(RbacMapper.class);
        AdminRoleMapper roleMapper = mock(AdminRoleMapper.class);
        AdminPermissions perms = new AdminPermissions(
                rbac,
                roleMapper,
                tools.jackson.databind.json.JsonMapper.builder().build());
        AdminRoleRow local = new AdminRoleRow();
        local.id = 4L;
        local.name = "客服";
        local.permissions = "[\"cs:case\"]";
        local.preset = true;
        when(rbac.roleIdsOf(7L)).thenReturn(java.util.List.of(4L));
        when(roleMapper.selectByIds(any())).thenReturn(java.util.List.of(local));
        java.util.function.Function<StaffMode, AdminAccountService> svc = mode -> new AdminAccountService(
                accounts,
                roleMapper,
                rbac,
                perms,
                passwords,
                sessions,
                mock(com.yuanyuan.user.api.AuditApi.class),
                new StaffAuthProperties(mode, new StaffAuthProperties.BreakGlass()),
                breakGlass,
                Clock.fixed(Instant.parse("2026-11-15T00:00:00Z"), ZoneOffset.UTC));

        AdminAccountRow a = account(false);
        a.idpSubject = "sub-7";
        a.status = "ACTIVE";
        a.passportPermissions = "[\"b2b:opportunity\"]";
        when(accounts.selectById(7L)).thenReturn(a);
        assertThat(svc.apply(StaffMode.PASSPORT).getAccount(7L).roles())
                .singleElement()
                .satisfies(r -> {
                    assertThat(r.name()).isEqualTo("Passport");
                    assertThat(r.permissions()).containsExactly("b2b:opportunity");
                });
        assertThat(svc.apply(StaffMode.LOCAL).getAccount(7L).roles())
                .singleElement()
                .satisfies(r -> assertThat(r.permissions()).containsExactly("cs:case"));

        a.passportPermissions = null;
        assertThat(svc.apply(StaffMode.PASSPORT).getAccount(7L).roles())
                .singleElement()
                .satisfies(r -> assertThat(r.permissions()).containsExactly("cs:case"));

        a.passportPermissions = "[\"b2b:opportunity\"]";
        a.breakGlass = true;
        assertThat(svc.apply(StaffMode.PASSPORT).getAccount(7L).roles())
                .singleElement()
                .satisfies(r -> assertThat(r.permissions()).containsExactly("cs:case"));
    }
}
