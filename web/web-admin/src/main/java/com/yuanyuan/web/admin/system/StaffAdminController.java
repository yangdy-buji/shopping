package com.yuanyuan.web.admin.system;

import com.yuanyuan.common.BizException;
import com.yuanyuan.common.CommonError;
import com.yuanyuan.common.PageQuery;
import com.yuanyuan.common.PageResult;
import com.yuanyuan.common.i18n.MessageText;
import com.yuanyuan.common.pii.PiiMasker;
import com.yuanyuan.common.web.auth.Auth;
import com.yuanyuan.common.web.auth.RequirePermission;
import com.yuanyuan.user.api.AdminAccountApi;
import com.yuanyuan.user.api.AuditApi;
import com.yuanyuan.user.api.Permissions;
import com.yuanyuan.user.api.StaffAuthProperties;
import com.yuanyuan.user.api.StaffAuthProperties.StaffMode;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/**
 * 系统设置：员工账号、角色与权限、审计日志（管理后台“系统设置”）。
 *
 * <p>PASSPORT 模式（变更 5-#785）下员工与角色在 Passport 管理，本地写接口一律 409；三个读接口（员工列表、角色列表、权限点目录）另接受
 * Passport 侧的成员 / 角色管理权限，供后台只读查看本应用的员工与角色（变更 iteration-5 #803）。PASSPORT 模式下员工列表的登录邮箱按
 * {@link PiiMasker#maskEmail} 掩码（只读查看不需要完整邮箱，完整信息在 Passport）。
 */
@Tag(name = "admin-system")
@RestController
@RequestMapping("/api/admin/v1/system")
class StaffAdminController {

    /**
     * Passport 授权给本应用管理员的成员管理权限（来自 Passport 令牌，不在本地权限点目录 {@link Permissions#ALL}，不登记到 Passport）。
     */
    static final String PASSPORT_MEMBERS_MANAGE = "passport:members:manage";

    /** Passport 授权给本应用管理员的角色管理权限（同上）。 */
    static final String PASSPORT_ROLES_MANAGE = "passport:roles:manage";

    private final AdminAccountApi accounts;
    private final AuditApi audit;
    private final StaffAuthProperties auth;

    StaffAdminController(AdminAccountApi accounts, AuditApi audit, StaffAuthProperties auth) {
        this.accounts = accounts;
        this.audit = audit;
        this.auth = auth;
    }

    record CreateAccountRequest(
            @NotBlank String loginEmail, @NotBlank String name, Set<String> roleIds) {}

    record CreatedAccountResponse(String accountId, String initialPassword) {}

    record AssignRolesRequest(Set<String> roleIds) {}

    record SaveRoleRequest(@NotBlank String name, Set<String> permissions) {}

    record AccountItem(
            String accountId,
            String loginEmail,
            String name,
            String status,
            boolean mfaEnrolled,
            List<RoleItem> roles,
            Instant lastLoginAt) {}

    record RoleItem(String roleId, String name, Set<String> permissions, boolean preset) {}

    record AuditItem(
            String id,
            String accountId,
            String action,
            String targetType,
            String targetId,
            Map<String, Object> detail,
            String ip,
            Instant createdAt) {}

    @Operation(summary = "员工账号列表")
    @RequirePermission({Permissions.SYSTEM_ACCOUNT, PASSPORT_MEMBERS_MANAGE})
    @GetMapping("/accounts")
    PageResult<AccountItem> listAccounts(
            @RequestParam(defaultValue = "1") int page, @RequestParam(defaultValue = "20") int size) {
        PageResult<AdminAccountApi.AccountView> r = accounts.listAccounts(new PageQuery(page, size));
        boolean mask = auth.staffMode() == StaffMode.PASSPORT;
        return new PageResult<>(
                r.items().stream()
                        .map(StaffAdminController::item)
                        .map(a -> mask ? masked(a) : a)
                        .toList(),
                r.total(),
                r.page(),
                r.size());
    }

    @Operation(
            operationId = "listBreakGlassAccounts",
            summary = "应急账号列表（break_glass = 1；PASSPORT 模式下“员工账号”页的“应急账号”一节，可对其重置凭证）")
    @RequirePermission(Permissions.SYSTEM_ACCOUNT)
    @GetMapping("/accounts/break-glass")
    List<AccountItem> listBreakGlassAccounts() {
        return accounts.listBreakGlassAccounts().stream()
                .map(StaffAdminController::item)
                .toList();
    }

    @Operation(summary = "创建员工账号；返回一次性初始密码")
    @RequirePermission(Permissions.SYSTEM_ACCOUNT)
    @PostMapping("/accounts")
    @ResponseStatus(HttpStatus.CREATED)
    CreatedAccountResponse create(@Valid @RequestBody CreateAccountRequest req, HttpServletRequest http) {
        AdminAccountApi.CreatedAccount r = accounts.createAccount(new AdminAccountApi.CreateAccountCommand(
                req.loginEmail(),
                req.name(),
                ids(req.roleIds()),
                Auth.admin(http).accountId()));
        return new CreatedAccountResponse(String.valueOf(r.accountId()), r.initialPassword());
    }

    @Operation(summary = "设置员工角色（立即清除其会话）")
    @RequirePermission(Permissions.SYSTEM_ACCOUNT)
    @PutMapping("/accounts/{accountId}/roles")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void assignRoles(@PathVariable String accountId, @RequestBody AssignRolesRequest req, HttpServletRequest http) {
        accounts.assignRoles(
                parse(accountId), ids(req.roleIds()), Auth.admin(http).accountId());
    }

    @Operation(summary = "停用员工（立即清除其会话）")
    @RequirePermission(Permissions.SYSTEM_ACCOUNT)
    @PostMapping("/accounts/{accountId}/disable")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void disable(@PathVariable String accountId, HttpServletRequest http) {
        long self = Auth.admin(http).accountId();
        if (parse(accountId) == self) {
            throw new BizException(
                    CommonError.COMMON_FORBIDDEN,
                    MessageText.variant(CommonError.COMMON_FORBIDDEN, "webAdmin.youCantDisableYourOwn"));
        }
        accounts.disable(parse(accountId), self);
    }

    @Operation(summary = "启用员工")
    @RequirePermission(Permissions.SYSTEM_ACCOUNT)
    @PostMapping("/accounts/{accountId}/enable")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void enable(@PathVariable String accountId, HttpServletRequest http) {
        accounts.enable(parse(accountId), Auth.admin(http).accountId());
    }

    @Operation(summary = "重置密码与 TOTP；返回新的一次性密码")
    @RequirePermission(Permissions.SYSTEM_ACCOUNT)
    @PostMapping("/accounts/{accountId}/reset")
    CreatedAccountResponse reset(@PathVariable String accountId, HttpServletRequest http) {
        AdminAccountApi.CreatedAccount r =
                accounts.resetCredentials(parse(accountId), Auth.admin(http).accountId(), http.getRemoteAddr());
        return new CreatedAccountResponse(String.valueOf(r.accountId()), r.initialPassword());
    }

    @Operation(summary = "角色列表")
    @RequirePermission({
        Permissions.SYSTEM_ROLE,
        Permissions.SYSTEM_ACCOUNT,
        PASSPORT_ROLES_MANAGE,
        PASSPORT_MEMBERS_MANAGE
    })
    @GetMapping("/roles")
    List<RoleItem> roles() {
        return accounts.listRoles().stream().map(StaffAdminController::role).toList();
    }

    @Operation(summary = "新建角色")
    @RequirePermission(Permissions.SYSTEM_ROLE)
    @PostMapping("/roles")
    @ResponseStatus(HttpStatus.CREATED)
    RoleItem createRole(@Valid @RequestBody SaveRoleRequest req, HttpServletRequest http) {
        long id = accounts.saveRole(new AdminAccountApi.SaveRoleCommand(
                null, req.name(), perms(req), Auth.admin(http).accountId()));
        return new RoleItem(String.valueOf(id), req.name(), perms(req), false);
    }

    @Operation(summary = "修改角色（持有该角色的员工须重新登录）")
    @RequirePermission(Permissions.SYSTEM_ROLE)
    @PutMapping("/roles/{roleId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void updateRole(@PathVariable String roleId, @Valid @RequestBody SaveRoleRequest req, HttpServletRequest http) {
        accounts.saveRole(new AdminAccountApi.SaveRoleCommand(
                parse(roleId), req.name(), perms(req), Auth.admin(http).accountId()));
    }

    @Operation(summary = "权限点目录")
    @RequirePermission({
        Permissions.SYSTEM_ROLE,
        Permissions.SYSTEM_ACCOUNT,
        PASSPORT_ROLES_MANAGE,
        PASSPORT_MEMBERS_MANAGE
    })
    @GetMapping("/permissions")
    List<Permissions.Definition> permissions() {
        return accounts.listPermissions();
    }

    @Operation(summary = "审计日志")
    @RequirePermission(Permissions.SYSTEM_AUDIT)
    @GetMapping("/audit-logs")
    PageResult<AuditItem> auditLogs(
            @RequestParam(required = false) String action,
            @RequestParam(required = false) String targetType,
            @RequestParam(required = false) String targetId,
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "50") int size) {
        PageResult<AuditApi.AuditView> r = audit.query(
                new AuditApi.AuditQuery(null, null, action, targetType, targetId, null, null),
                new PageQuery(page, size));
        return new PageResult<>(
                r.items().stream()
                        .map(v -> new AuditItem(
                                String.valueOf(v.id()),
                                String.valueOf(v.accountId()),
                                v.action(),
                                v.targetType(),
                                v.targetId(),
                                v.detail(),
                                v.ip(),
                                v.createdAt()))
                        .toList(),
                r.total(),
                r.page(),
                r.size());
    }

    private static AccountItem item(AdminAccountApi.AccountView v) {
        return new AccountItem(
                String.valueOf(v.accountId()),
                v.loginEmail(),
                v.name(),
                v.status(),
                v.mfaEnrolled(),
                v.roles().stream().map(StaffAdminController::role).toList(),
                v.lastLoginAt());
    }

    private static AccountItem masked(AccountItem a) {
        return new AccountItem(
                a.accountId(),
                a.loginEmail() == null ? null : PiiMasker.maskEmail(a.loginEmail()),
                a.name(),
                a.status(),
                a.mfaEnrolled(),
                a.roles(),
                a.lastLoginAt());
    }

    private static RoleItem role(AdminAccountApi.RoleView r) {
        return new RoleItem(String.valueOf(r.roleId()), r.name(), r.permissions(), r.preset());
    }

    private static Set<String> perms(SaveRoleRequest req) {
        return req.permissions() == null ? Set.of() : req.permissions();
    }

    private static Set<Long> ids(Set<String> ids) {
        return ids == null
                ? Set.of()
                : ids.stream().map(StaffAdminController::parse).collect(Collectors.toSet());
    }

    private static long parse(String id) {
        try {
            return Long.parseLong(id);
        } catch (NumberFormatException e) {
            throw new BizException(CommonError.COMMON_NOT_FOUND);
        }
    }
}
