package com.yuanyuan.user.api;

import com.yuanyuan.common.PageQuery;
import com.yuanyuan.common.PageResult;
import java.time.Instant;
import java.util.List;
import java.util.Set;

/** 员工账号、角色与权限（调用方：web-admin“系统设置”）。写操作记审计；停用与改角色立即清除其会话。 */
public interface AdminAccountApi {

    /** 返回一次性展示的初始密码；员工首次登录须绑定 TOTP 并修改密码。 */
    CreatedAccount createAccount(CreateAccountCommand cmd);

    void disable(long accountId, long operatorId);

    void enable(long accountId, long operatorId);

    void assignRoles(long accountId, Set<Long> roleIds, long operatorId);

    /** 重置密码并清除 TOTP 绑定，返回新的一次性密码。 */
    default CreatedAccount resetCredentials(long accountId, long operatorId) {
        return resetCredentials(accountId, operatorId, null);
    }

    /**
     * 同 {@link #resetCredentials(long, long)}；PASSPORT 模式下只允许应急账号（其余 409）。目标是应急账号时给
     * {@code shop.auth.break-glass.notify} 发 {@code BREAK_GLASS_RESET} 通知（变更 5-#785）。
     *
     * @param ip 操作人来源 IP（通知用，可为空）
     */
    CreatedAccount resetCredentials(long accountId, long operatorId, String ip);

    /** 应急账号（{@code break_glass = 1}）列表，按 ID 排序；PASSPORT 模式下后台“员工账号”页的“应急账号”一节用（变更 5-#785）。 */
    List<AccountView> listBreakGlassAccounts();

    long saveRole(SaveRoleCommand cmd);

    PageResult<AccountView> listAccounts(PageQuery page);

    List<RoleView> listRoles();

    List<Permissions.Definition> listPermissions();

    AccountView getAccount(long accountId);

    record CreateAccountCommand(String loginEmail, String name, Set<Long> roleIds, long operatorId) {}

    record CreatedAccount(long accountId, String initialPassword) {}

    record SaveRoleCommand(Long roleId, String name, Set<String> permissionCodes, long operatorId) {}

    record AccountView(
            long accountId,
            String loginEmail,
            String name,
            String status,
            boolean mfaEnrolled,
            List<RoleView> roles,
            Instant lastLoginAt) {}

    record RoleView(long roleId, String name, Set<String> permissions, boolean preset) {}
}
