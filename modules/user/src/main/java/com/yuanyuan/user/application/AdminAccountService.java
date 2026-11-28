package com.yuanyuan.user.application;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper;
import com.yuanyuan.common.BizException;
import com.yuanyuan.common.CommonError;
import com.yuanyuan.common.PageQuery;
import com.yuanyuan.common.PageResult;
import com.yuanyuan.common.crypto.Hashes;
import com.yuanyuan.common.i18n.MessageText;
import com.yuanyuan.user.api.AdminAccountApi;
import com.yuanyuan.user.api.AuditApi;
import com.yuanyuan.user.api.Permissions;
import com.yuanyuan.user.api.StaffAuthProperties;
import com.yuanyuan.user.api.StaffAuthProperties.StaffMode;
import com.yuanyuan.user.api.UserError;
import com.yuanyuan.user.domain.AdminStatus;
import com.yuanyuan.user.domain.EmailAddresses;
import com.yuanyuan.user.infrastructure.AdminAccountMapper;
import com.yuanyuan.user.infrastructure.AdminAccountRow;
import com.yuanyuan.user.infrastructure.AdminRoleMapper;
import com.yuanyuan.user.infrastructure.AdminRoleRow;
import com.yuanyuan.user.infrastructure.PasswordHasher;
import com.yuanyuan.user.infrastructure.RbacMapper;
import java.time.Clock;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
class AdminAccountService implements AdminAccountApi {

    private static final Set<String> KNOWN =
            Permissions.ALL.stream().map(Permissions.Definition::code).collect(Collectors.toSet());

    private final AdminAccountMapper accounts;
    private final AdminRoleMapper roles;
    private final RbacMapper rbac;
    private final AdminPermissions permissions;
    private final PasswordHasher passwords;
    private final LoginSessions sessions;
    private final AuditApi audit;
    private final StaffAuthProperties auth;
    private final BreakGlassPolicy breakGlass;
    private final Clock clock;

    AdminAccountService(
            AdminAccountMapper accounts,
            AdminRoleMapper roles,
            RbacMapper rbac,
            AdminPermissions permissions,
            PasswordHasher passwords,
            LoginSessions sessions,
            AuditApi audit,
            StaffAuthProperties auth,
            BreakGlassPolicy breakGlass,
            Clock clock) {
        this.accounts = accounts;
        this.roles = roles;
        this.rbac = rbac;
        this.permissions = permissions;
        this.passwords = passwords;
        this.sessions = sessions;
        this.audit = audit;
        this.auth = auth;
        this.breakGlass = breakGlass;
        this.clock = clock;
    }

    @Override
    @Transactional
    public CreatedAccount createAccount(CreateAccountCommand cmd) {
        requireLocalMode();
        String email = EmailAddresses.normalize(cmd.loginEmail());
        if (!EmailAddresses.isValid(email) || cmd.name() == null || cmd.name().isBlank()) {
            throw new BizException(CommonError.COMMON_INVALID_ARGUMENT);
        }
        if (accounts.selectCount(new QueryWrapper<AdminAccountRow>().eq("login_email", email)) > 0) {
            throw new BizException(UserError.USER_ADMIN_EMAIL_TAKEN);
        }
        String initial = Hashes.randomToken(12);
        AdminAccountRow a = newAccount(email, cmd.name().trim(), initial, true);
        accounts.insert(a);
        setRoles(a.id, cmd.roleIds());
        audit(cmd.operatorId(), "system:account:create", a.id, Map.of("roleIds", cmd.roleIds()));
        return new CreatedAccount(a.id, initial);
    }

    /** 初始化第一个管理员（环境变量提供的密码，不要求首次改密，仍须绑定 TOTP）。 */
    @Transactional
    public boolean bootstrapIfEmpty(String email, String password, String name) {
        if (rbac.countAccounts() > 0) {
            return false;
        }
        AdminCredentials.requireStrong(password);
        AdminAccountRow a = newAccount(EmailAddresses.normalize(email), name, password, false);
        accounts.insert(a);
        rbac.addRole(a.id, 1L);
        return true;
    }

    /** 只更新状态列：整行 updateById 会把并发登录、改密写入的列回写成旧值。 */
    private void updateStatus(long accountId, AdminStatus status) {
        accounts.update(
                null,
                new UpdateWrapper<AdminAccountRow>()
                        .eq("id", accountId)
                        .set("status", status.name())
                        .set("updated_at", now())
                        .setSql("version = version + 1"));
    }

    private AdminAccountRow newAccount(String email, String name, String password, boolean mustChange) {
        LocalDateTime now = now();
        AdminAccountRow a = new AdminAccountRow();
        a.loginEmail = email;
        a.name = name;
        a.passwordHash = passwords.hash(password);
        a.mustChangePassword = mustChange;
        a.status = AdminStatus.ACTIVE.name();
        a.version = 0;
        a.createdAt = now;
        a.updatedAt = now;
        return a;
    }

    @Override
    @Transactional
    public void disable(long accountId, long operatorId) {
        requireLocalMode();
        get(accountId);
        updateStatus(accountId, AdminStatus.DISABLED);
        sessions.revokeAll("ADMIN", accountId);
        audit(operatorId, "system:account:disable", accountId, Map.of());
    }

    @Override
    @Transactional
    public void enable(long accountId, long operatorId) {
        requireLocalMode();
        get(accountId);
        updateStatus(accountId, AdminStatus.ACTIVE);
        audit(operatorId, "system:account:enable", accountId, Map.of());
    }

    @Override
    @Transactional
    public void assignRoles(long accountId, Set<Long> roleIds, long operatorId) {
        requireLocalMode();
        get(accountId);
        setRoles(accountId, roleIds);
        // 权限在登录时写入会话：变更后立即清除其会话，重新登录取新权限
        sessions.revokeAll("ADMIN", accountId);
        audit(operatorId, "system:account:roles", accountId, Map.of("roleIds", roleIds));
    }

    @Override
    @Transactional
    public CreatedAccount resetCredentials(long accountId, long operatorId, String ip) {
        AdminAccountRow target = get(accountId);
        // 应急账号由本地凭证登录（计划 Task 8），PASSPORT 模式下仍可在本地重置
        if (!Boolean.TRUE.equals(target.breakGlass)) {
            requireLocalMode();
        }
        String initial = Hashes.randomToken(12);
        // 一条语句同时换初始密码、要求改密并清除 TOTP 绑定（null 须显式 set）
        accounts.update(
                null,
                new UpdateWrapper<AdminAccountRow>()
                        .eq("id", accountId)
                        .set("password_hash", passwords.hash(initial))
                        .set("must_change_password", true)
                        .set("mfa_secret_enc", null)
                        .set("updated_at", now())
                        .setSql("version = version + 1"));
        sessions.revokeAll("ADMIN", accountId);
        audit(operatorId, "system:account:reset", accountId, Map.of());
        if (Boolean.TRUE.equals(target.breakGlass)) {
            // 重置人拿到初始密码、可自己绑定 TOTP：凭证在 Passport 管控之外，通知安全邮箱（提交后发送）
            breakGlass.notifyReset(target, operatorId, ip);
        }
        return new CreatedAccount(accountId, initial);
    }

    @Override
    @Transactional
    public long saveRole(SaveRoleCommand cmd) {
        requireLocalMode();
        if (cmd.name() == null || cmd.name().isBlank()) {
            throw new BizException(CommonError.COMMON_INVALID_ARGUMENT);
        }
        Set<String> codes = new LinkedHashSet<>(cmd.permissionCodes());
        codes.removeIf(c -> !KNOWN.contains(c));
        LocalDateTime now = now();
        AdminRoleRow r;
        if (cmd.roleId() == null) {
            r = new AdminRoleRow();
            r.preset = false;
            r.version = 0;
            r.createdAt = now;
        } else {
            r = roles.selectById(cmd.roleId());
            if (r == null) {
                throw new BizException(UserError.USER_ROLE_NOT_FOUND);
            }
            if (Boolean.TRUE.equals(r.preset)
                    && permissions.parse(r.permissions).contains("*")) {
                // 管理员角色固定为全部权限
                throw new BizException(
                        CommonError.COMMON_FORBIDDEN,
                        MessageText.variant(CommonError.COMMON_FORBIDDEN, "user.adminRoleImmutable"));
            }
        }
        r.name = cmd.name().trim();
        r.permissions = permissions.toJson(codes);
        r.updatedAt = now;
        if (r.id == null) {
            roles.insert(r);
        } else {
            roles.updateById(r);
            for (Long accountId : accountsWithRole(r.id)) {
                sessions.revokeAll("ADMIN", accountId);
            }
        }
        audit(cmd.operatorId(), "system:role:save", r.id, Map.of("permissions", codes));
        return r.id;
    }

    private List<Long> accountsWithRole(long roleId) {
        return accounts.selectList(new QueryWrapper<AdminAccountRow>().select("id")).stream()
                .map(a -> a.id)
                .filter(id -> rbac.roleIdsOf(id).contains(roleId))
                .toList();
    }

    @Override
    public PageResult<AccountView> listAccounts(PageQuery page) {
        long total = accounts.selectCount(null);
        List<AccountView> items = accounts
                .selectList(new QueryWrapper<AdminAccountRow>()
                        .orderByAsc("id")
                        .last("LIMIT " + page.size() + " OFFSET " + page.offset()))
                .stream()
                .map(this::view)
                .toList();
        return PageResult.of(items, total, page);
    }

    @Override
    public List<AccountView> listBreakGlassAccounts() {
        return accounts
                .selectList(new QueryWrapper<AdminAccountRow>()
                        .eq("break_glass", true)
                        .orderByAsc("id"))
                .stream()
                .map(this::view)
                .toList();
    }

    @Override
    public List<RoleView> listRoles() {
        return roles.selectList(new QueryWrapper<AdminRoleRow>().orderByAsc("id")).stream()
                .map(this::roleView)
                .toList();
    }

    @Override
    public List<Permissions.Definition> listPermissions() {
        return Permissions.ALL;
    }

    @Override
    public AccountView getAccount(long accountId) {
        return view(get(accountId));
    }

    /** PASSPORT 模式下权限快照对应的“角色”（变更 5-#788）：id 0、不是预设，只承载权限集合。 */
    static final long PASSPORT_SNAPSHOT_ROLE_ID = 0L;

    static final String PASSPORT_SNAPSHOT_ROLE_NAME = "Passport";

    private AccountView view(AdminAccountRow a) {
        List<RoleView> rv;
        if (auth.staffMode() == StaffMode.PASSPORT
                && a.idpSubject != null
                && a.passportPermissions != null
                && !Boolean.TRUE.equals(a.breakGlass)) {
            // PASSPORT 模式：本地角色表冻结，权限以最近一次经 Passport 登录的快照为准（变更 5-#788）。
            // 快照为空数组（角色已变、待重新登录）时没有任何权限；从没经 Passport 登录过的（迁移导入）沿用本地角色。
            rv = List.of(new RoleView(
                    PASSPORT_SNAPSHOT_ROLE_ID,
                    PASSPORT_SNAPSHOT_ROLE_NAME,
                    new LinkedHashSet<>(permissions.parse(a.passportPermissions)),
                    false));
        } else {
            List<Long> ids = rbac.roleIdsOf(a.id);
            rv = ids.isEmpty()
                    ? List.of()
                    : roles.selectByIds(ids).stream().map(this::roleView).toList();
        }
        return new AccountView(
                a.id,
                a.loginEmail,
                a.name,
                a.status,
                a.mfaSecretEnc != null,
                rv,
                a.lastLoginAt == null ? null : a.lastLoginAt.toInstant(ZoneOffset.UTC));
    }

    private RoleView roleView(AdminRoleRow r) {
        return new RoleView(
                r.id, r.name, new LinkedHashSet<>(permissions.parse(r.permissions)), Boolean.TRUE.equals(r.preset));
    }

    private void setRoles(long accountId, Set<Long> roleIds) {
        rbac.clearRoles(accountId);
        for (Long roleId : roleIds) {
            if (roles.selectById(roleId) == null) {
                throw new BizException(UserError.USER_ROLE_NOT_FOUND);
            }
            rbac.addRole(accountId, roleId);
        }
    }

    /** PASSPORT 模式下员工账号与角色在 Passport 管理（变更 5-#785，规格 §7.3）：本地写操作一律 409。 */
    private void requireLocalMode() {
        if (auth.staffMode() == StaffMode.PASSPORT) {
            throw new BizException(UserError.USER_MANAGED_BY_PASSPORT);
        }
    }

    private AdminAccountRow get(long accountId) {
        AdminAccountRow a = accounts.selectById(accountId);
        if (a == null) {
            throw new BizException(UserError.USER_ADMIN_NOT_FOUND);
        }
        return a;
    }

    private void audit(long operatorId, String action, long targetId, Map<String, Object> detail) {
        audit.record(new AuditApi.AuditRecordCommand(
                null, "ADMIN", operatorId, 1L, action, "ADMIN_ACCOUNT", String.valueOf(targetId), detail, null, null));
    }

    private LocalDateTime now() {
        return LocalDateTime.ofInstant(clock.instant(), ZoneOffset.UTC);
    }
}
