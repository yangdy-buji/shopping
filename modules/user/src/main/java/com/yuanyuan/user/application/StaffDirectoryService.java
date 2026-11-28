package com.yuanyuan.user.application;

import com.yuanyuan.common.BizException;
import com.yuanyuan.common.CommonError;
import com.yuanyuan.common.crypto.Hashes;
import com.yuanyuan.common.pii.PiiMasker;
import com.yuanyuan.user.api.AuditApi;
import com.yuanyuan.user.api.PassportApi;
import com.yuanyuan.user.api.PassportApi.PassportCallException;
import com.yuanyuan.user.api.PassportApi.PassportMember;
import com.yuanyuan.user.api.StaffDirectoryApi;
import com.yuanyuan.user.api.UserError;
import com.yuanyuan.user.domain.AdminStatus;
import com.yuanyuan.user.domain.EmailAddresses;
import com.yuanyuan.user.infrastructure.AdminAccountMapper;
import com.yuanyuan.user.infrastructure.AdminAccountRow;
import java.time.Clock;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.dao.PessimisticLockingFailureException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 影子账号目录（变更 5-#785，规格 §7.3）。
 *
 * <p>并发：同一 sub 的并发首次登录靠唯一索引 uk_admin_account_idp_subject 与 uk_login_email 兜底，插入或关联撞上唯一键时重读
 * （库的隔离级别为 READ COMMITTED，重读能看到对方已提交的行）。关联用 {@code idp_subject IS NULL} 条件更新，永不覆盖已有的 sub。
 *
 * <p>日志：邮箱只记掩码（{@link PiiMasker}），sub 只记前 8 位。
 */
@Service
class StaffDirectoryService implements StaffDirectoryApi {

    private static final Logger log = LoggerFactory.getLogger(StaffDirectoryService.class);

    /** 影子账号的占位密码哈希：不是 Argon2 编码，永远匹配不上（本地登录必失败）。 */
    static final String UNUSABLE_PASSWORD_HASH = "!passport";

    static final String SYNC_ACTION = "system:account:sync";

    private static final int NAME_MAX = 64;
    private static final int MAX_ATTEMPTS = 3;

    private final AdminAccountMapper accounts;
    private final PassportApi passport;
    private final AuditApi audit;
    private final Clock clock;
    private final TransactionTemplate tx;

    StaffDirectoryService(
            AdminAccountMapper accounts,
            PassportApi passport,
            AuditApi audit,
            Clock clock,
            PlatformTransactionManager transactions) {
        this.accounts = accounts;
        this.passport = passport;
        this.audit = audit;
        this.clock = clock;
        this.tx = new TransactionTemplate(transactions);
    }

    @Override
    public Staff resolveForLogin(String sub, String email, String name) {
        requireSubject(sub);
        AdminAccountRow row = accounts.selectBySubject(sub);
        if (row == null) {
            String normalized = requireEmail(email);
            row = linkOrCreate(sub, normalized, displayName(name, normalized), AdminStatus.ACTIVE);
        }
        row = refreshProfile(row, sub, email, name);
        // 每次解析都回写：幂等，且能补上之前失败的回写
        writeBackExternalId(sub, row.id);
        return staff(row);
    }

    /**
     * 令牌里的邮箱、姓名与影子账号不同时更新（只写这两列，不改 status），并重读库返回当前行，调用方据库里的 status 判定能否登录。
     * 邮箱缺失或不合法时只刷新姓名；新邮箱已被别的账号占用时不改邮箱（记 WARN，只含掩码邮箱），不阻止登录：登录身份以 sub 为准，
     * 邮箱冲突由对账（{@link #applyMember}）报出。
     */
    private AdminAccountRow refreshProfile(AdminAccountRow row, String sub, String email, String name) {
        String normalized = EmailAddresses.normalize(email);
        String newEmail = EmailAddresses.isValid(normalized) ? normalized : row.loginEmail;
        String newName = name == null || name.isBlank() ? row.name : displayName(name, newEmail);
        if (newEmail.equals(row.loginEmail) && newName.equals(row.name)) {
            return row;
        }
        try {
            accounts.updateProfileBySubject(sub, newEmail, newName, now());
        } catch (DuplicateKeyException e) {
            log.warn(
                    "staff email refresh skipped, address belongs to another account: accountId={} sub={} email={}",
                    row.id,
                    shortSub(sub),
                    PiiMasker.maskEmail(newEmail));
            if (!newName.equals(row.name)) {
                accounts.updateProfileBySubject(sub, row.loginEmail, newName, now());
            }
        }
        AdminAccountRow fresh = accounts.selectBySubject(sub);
        return fresh == null ? row : fresh;
    }

    /**
     * 在本方法自己的事务里执行；并发建号或关联撞上死锁 / 锁等待超时时整笔重试一次（MySQL 死锁会回滚整个事务，只能重开事务再做）。
     * 调用方已在事务中时加入调用方事务、不重试，锁异常原样抛出（{@link PessimisticLockingFailureException}，可稍后重试）。
     */
    @Override
    public Change applyMember(PassportMember m) {
        if (TransactionSynchronizationManager.isActualTransactionActive()) {
            return tx.execute(status -> applyMemberInTx(m));
        }
        try {
            return tx.execute(status -> applyMemberInTx(m));
        } catch (PessimisticLockingFailureException e) {
            log.warn(
                    "staff member sync hit a lock conflict, retrying once: sub={} cause={}",
                    shortSub(m.sub()),
                    e.getClass().getSimpleName());
            return tx.execute(status -> applyMemberInTx(m));
        }
    }

    private Change applyMemberInTx(PassportMember m) {
        requireSubject(m.sub());
        String email = requireEmail(m.email());
        String name = displayName(m.name(), email);
        AdminStatus status = memberStatus(m.accountEnabled(), m.status());

        AdminAccountRow row = accounts.selectBySubject(m.sub());
        if (row == null) {
            row = linkOrCreate(m.sub(), email, name, status);
        }
        String before = row.status;
        if (!email.equals(row.loginEmail) || !name.equals(row.name) || !status.is(row.status)) {
            try {
                accounts.updateFromPassport(m.sub(), email, name, status.name(), now());
            } catch (DuplicateKeyException e) {
                // 新邮箱已是另一个本地账号的登录邮箱：不覆盖、不合并
                AdminAccountRow holder = accounts.selectByEmail(email);
                throw conflict(email, holder == null ? null : holder.idpSubject, m.sub());
            }
        }
        boolean statusChanged = !status.is(before);
        if (statusChanged) {
            auditSync(row.id, before, status);
        }
        boolean accessChanged = compareAccess(row, m);
        if (!String.valueOf(row.id).equals(m.externalId())) {
            writeBackExternalId(m.sub(), row.id);
        }
        return new Change(row.id, statusChanged, status.name(), accessChanged);
    }

    @Override
    public boolean accessChanged(PassportMember m) {
        requireSubject(m.sub());
        AdminAccountRow row = accounts.selectBySubject(m.sub());
        return row != null && compareAccess(row, m);
    }

    @Override
    public void acknowledgeAccess(PassportMember m) {
        requireSubject(m.sub());
        String fp = accessFingerprint(m.roles(), memberStatus(m.accountEnabled(), m.status()));
        if (fp != null) {
            accounts.updateAccessFingerprint(m.sub(), fp, false);
            // 角色已变、会话已删：旧快照作废，下次经 Passport 登录时重写（变更 5-#788）
            accounts.updatePermissionSnapshot(m.sub(), SNAPSHOT_PENDING_RELOGIN, now());
        }
    }

    /** 权限快照的序列化（JSON 数组；与本地角色的 permissions 列同一格式）。 */
    private static final tools.jackson.databind.json.JsonMapper SNAPSHOT_JSON =
            tools.jackson.databind.json.JsonMapper.builder().build();

    /** 角色已变、待重新登录时的快照：空数组（不回落到冻结的本地角色）。 */
    static final String SNAPSHOT_PENDING_RELOGIN = "[]";

    @Override
    public void recordPermissions(String sub, List<String> permissions) {
        requireSubject(sub);
        if (permissions == null) {
            return;
        }
        List<String> codes = permissions.stream()
                .filter(p -> p != null && !p.isBlank())
                .map(String::trim)
                .distinct()
                .sorted()
                .toList();
        accounts.updatePermissionSnapshot(sub, SNAPSHOT_JSON.writeValueAsString(codes), now());
    }

    @Override
    public void baselineAccess(String sub, List<String> roles) {
        requireSubject(sub);
        String fp = accessFingerprint(roles, AdminStatus.ACTIVE);
        if (fp != null) {
            accounts.updateAccessFingerprint(sub, fp, true);
        }
    }

    /** 比较角色指纹；还没有基线时记下基线（条件更新，不覆盖并发写下的）并返回 false。 */
    private boolean compareAccess(AdminAccountRow row, PassportMember m) {
        String fp = accessFingerprint(m.roles(), memberStatus(m.accountEnabled(), m.status()));
        if (fp == null) {
            return false;
        }
        if (row.passportAccessFp == null) {
            accounts.updateAccessFingerprint(m.sub(), fp, true);
            return false;
        }
        return !row.passportAccessFp.equals(fp);
    }

    /** “角色键（排序去重）+ 映射后的状态”的 SHA-256；角色为 null（Passport 没给）时返回 null，不参与比较。 */
    static String accessFingerprint(List<String> roles, AdminStatus status) {
        if (roles == null) {
            return null;
        }
        String keys = roles.stream()
                .filter(r -> r != null && !r.isBlank())
                .map(String::trim)
                .distinct()
                .sorted()
                .collect(Collectors.joining(","));
        return Hashes.sha256Hex(status.name() + "|" + keys);
    }

    @Override
    public Optional<Change> applyStatus(String sub, boolean accountEnabled, String memberStatus, String externalId) {
        requireSubject(sub);
        return Optional.ofNullable(tx.execute(s -> applyStatusInTx(sub, accountEnabled, memberStatus, externalId)));
    }

    private Change applyStatusInTx(String sub, boolean accountEnabled, String memberStatus, String externalId) {
        AdminAccountRow row = accounts.selectBySubject(sub);
        if (row == null) {
            return null;
        }
        AdminStatus status = memberStatus(accountEnabled, memberStatus);
        boolean statusChanged = !status.is(row.status);
        if (statusChanged) {
            accounts.updateStatusBySubject(sub, status.name(), now());
            auditSync(row.id, row.status, status);
        }
        if (externalId != null && !String.valueOf(row.id).equals(externalId)) {
            writeBackExternalId(sub, row.id);
        }
        return new Change(row.id, statusChanged, status.name());
    }

    private static AdminStatus memberStatus(boolean accountEnabled, String memberStatus) {
        return accountEnabled && "ACTIVE".equals(memberStatus) ? AdminStatus.ACTIVE : AdminStatus.DISABLED;
    }

    private void auditSync(long accountId, String from, AdminStatus to) {
        Map<String, Object> detail = new LinkedHashMap<>();
        detail.put("from", from);
        detail.put("to", to.name());
        audit.record(new AuditApi.AuditRecordCommand(
                null, "SYSTEM", 0, 1L, SYNC_ACTION, "ADMIN_ACCOUNT", String.valueOf(accountId), detail, null, null));
    }

    @Override
    public Optional<Staff> findBySubject(String sub) {
        if (sub == null || sub.isBlank()) {
            return Optional.empty();
        }
        return Optional.ofNullable(accounts.selectBySubject(sub)).map(StaffDirectoryService::staff);
    }

    /**
     * 按邮箱关联迁移前的本地账号，没有则新建影子账号。撞上唯一键（并发首次登录、并发关联）时重读后重试，最多 {@value #MAX_ATTEMPTS} 轮。
     */
    private AdminAccountRow linkOrCreate(String sub, String email, String name, AdminStatus status) {
        for (int attempt = 0; attempt < MAX_ATTEMPTS; attempt++) {
            AdminAccountRow bySub = accounts.selectBySubject(sub);
            if (bySub != null) {
                return bySub;
            }
            AdminAccountRow byEmail = accounts.selectByEmail(email);
            if (byEmail != null) {
                // 应急账号永不按邮箱关联到 Passport（它要在 Passport 不可用时独立可用）
                if (Boolean.TRUE.equals(byEmail.breakGlass)) {
                    throw conflict(email, byEmail.idpSubject, sub);
                }
                if (byEmail.idpSubject != null) {
                    if (byEmail.idpSubject.equals(sub)) {
                        return byEmail;
                    }
                    throw conflict(email, byEmail.idpSubject, sub);
                }
                try {
                    if (accounts.linkSubject(byEmail.id, sub, now()) == 1) {
                        log.info("staff account linked to passport: accountId={} sub={}", byEmail.id, shortSub(sub));
                        return accounts.selectById(byEmail.id);
                    }
                } catch (DuplicateKeyException e) {
                    // 这个 sub 刚被并发建成了另一个影子账号：下一轮按 sub 读到它
                }
                continue;
            }
            AdminAccountRow shadow = newShadow(sub, email, name, status);
            try {
                accounts.insert(shadow);
                log.info("staff shadow account created: accountId={} sub={}", shadow.id, shortSub(sub));
                return shadow;
            } catch (DuplicateKeyException e) {
                // 并发首次登录已建（下一轮按 sub 重读），或同邮箱账号刚出现（按邮箱重新判定）
            }
        }
        throw new BizException(CommonError.COMMON_CONFLICT);
    }

    private AdminAccountRow newShadow(String sub, String email, String name, AdminStatus status) {
        LocalDateTime now = now();
        AdminAccountRow a = new AdminAccountRow();
        a.loginEmail = email;
        a.name = name;
        a.idpSubject = sub;
        a.passwordHash = UNUSABLE_PASSWORD_HASH;
        a.mustChangePassword = false;
        a.mfaSecretEnc = null;
        a.status = status.name();
        a.version = 0;
        a.createdAt = now;
        a.updatedAt = now;
        return a;
    }

    /** 记 ERROR 并返回冲突异常：日志只含掩码邮箱与两个 sub 的前 8 位（Review Focus 5）。 */
    private static BizException conflict(String email, String existingSub, String incomingSub) {
        log.error(
                "staff subject conflict, refused: email={} existingSub={} incomingSub={}",
                PiiMasker.maskEmail(email),
                shortSub(existingSub),
                shortSub(incomingSub));
        return new BizException(UserError.USER_STAFF_SUBJECT_CONFLICT);
    }

    /** 提交后在虚拟线程里回写 Passport 外部 ID（回滚的建号不会被回写）；没有事务时立即发起。失败只记 WARN（不含邮箱）。 */
    private void writeBackExternalId(String sub, long accountId) {
        Runnable call =
                () -> Thread.ofVirtual().name("passport-external-id").start(() -> putExternalId(sub, accountId));
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    call.run();
                }
            });
        } else {
            call.run();
        }
    }

    private void putExternalId(String sub, long accountId) {
        try {
            passport.putExternalId(sub, accountId);
        } catch (PassportCallException e) {
            log.warn(
                    "passport external id write-back failed: accountId={} sub={} status={} error={}",
                    accountId,
                    shortSub(sub),
                    e.status(),
                    e.error());
        } catch (RuntimeException e) {
            log.warn(
                    "passport external id write-back failed: accountId={} sub={} cause={}",
                    accountId,
                    shortSub(sub),
                    e.getClass().getSimpleName());
        }
    }

    private static void requireSubject(String sub) {
        if (sub == null || sub.isBlank()) {
            throw new BizException(CommonError.COMMON_INVALID_ARGUMENT);
        }
    }

    private static String requireEmail(String email) {
        String normalized = EmailAddresses.normalize(email);
        if (!EmailAddresses.isValid(normalized)) {
            throw new BizException(CommonError.COMMON_INVALID_ARGUMENT);
        }
        return normalized;
    }

    /** 姓名为空时用邮箱的本地部分；最长 64 个字符（列宽，utf8mb4 按码点计，不拆代理对）。 */
    static String displayName(String name, String email) {
        String n = name == null || name.isBlank() ? email.substring(0, email.indexOf('@')) : name.trim();
        return n.codePointCount(0, n.length()) <= NAME_MAX ? n : n.substring(0, n.offsetByCodePoints(0, NAME_MAX));
    }

    static String shortSub(String sub) {
        if (sub == null) {
            return "null";
        }
        return sub.length() <= 8 ? sub : sub.substring(0, 8);
    }

    private static Staff staff(AdminAccountRow a) {
        return new Staff(a.id, a.status, a.name);
    }

    private LocalDateTime now() {
        return LocalDateTime.ofInstant(clock.instant(), ZoneOffset.UTC);
    }
}
