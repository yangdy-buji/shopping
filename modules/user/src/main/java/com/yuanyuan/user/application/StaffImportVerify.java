package com.yuanyuan.user.application;

import static com.yuanyuan.user.api.StaffImportApi.FAILED;
import static com.yuanyuan.user.api.StaffImportApi.OK;
import static com.yuanyuan.user.application.StaffImportReports.list;
import static com.yuanyuan.user.application.StaffImportReports.mask;
import static com.yuanyuan.user.application.StaffImportReports.prefix;

import com.yuanyuan.user.api.PassportApi;
import com.yuanyuan.user.api.PassportApi.ImportReport;
import com.yuanyuan.user.api.PassportApi.PassportCallException;
import com.yuanyuan.user.api.PassportApi.PassportMember;
import com.yuanyuan.user.api.PassportApi.PresetDiff;
import com.yuanyuan.user.application.StaffImportSource.LocalAccount;
import com.yuanyuan.user.application.StaffImportSource.LocalRole;
import com.yuanyuan.user.application.StaffImportSource.Snapshot;
import com.yuanyuan.user.domain.AdminStatus;
import com.yuanyuan.user.domain.PresetRoles;
import com.yuanyuan.user.domain.PresetRoles.PresetRole;
import java.io.PrintStream;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/** --verify：核对本地与 Passport 的员工、角色与权限。 */
@Component
@Profile("staff-import")
class StaffImportVerify {

    /** Passport 给非预设角色的键前缀（Passport {@code AppMemberImportService.CUSTOM_ROLE_PREFIX}）。 */
    static final String CUSTOM_ROLE_PREFIX = "local-";

    /** 持有这两个码的账号，Passport 另外授予的管理预设（规格 §8 第 5 步），不是本应用的权限。 */
    static final Map<String, String> EXTRA_ROLES =
            Map.of("system:account", "members_admin", "system:role", "roles_admin");

    private static final Logger log = LoggerFactory.getLogger(StaffImportVerify.class);

    private final StaffImportSource source;
    private final StaffImportReports reports;
    private final JdbcClient jdbc;
    private final AdminPermissions permissions;
    private final PassportApi passport;

    StaffImportVerify(
            StaffImportSource source,
            StaffImportReports reports,
            JdbcClient jdbc,
            AdminPermissions permissions,
            PassportApi passport) {
        this.source = source;
        this.reports = reports;
        this.jdbc = jdbc;
        this.permissions = permissions;
        this.passport = passport;
    }

    /**
     * 核对已关联（idp_subject 非空）的账号。Passport 的服务接口只返回成员的角色键，不返回其权限，所以：
     *
     * <ul>
     *   <li>roles：本地角色按 {@link PresetRoles}（预设键）或 {@code local-<id>} 映射，再按 Passport 的规则加上
     *       members_admin / roles_admin（本地并集字面含 system:account / system:role 时），与 Passport 成员的角色键比较；
     *   <li>permissions：Passport 侧并集 = 成员各角色键对应的本地角色的权限并集（导入时 Passport 用生产权限原值写入预设与自定义角色），
     *       与本地 {@link AdminPermissions} 并集比较；导入开启时另做一次只含角色的试运行，任一预设角色内容与生产不同记为差异
     *       （导入关闭时 Passport 返回 404，跳过并提示）；
     *   <li>status：Passport 成员按对账同一规则映射（accountEnabled 且 ACTIVE 为 ACTIVE，其余为 DISABLED），与本地比较；
     *   <li>email：忽略大小写比较。
     * </ul>
     *
     * 不是 Passport 成员的已关联账号记为差异；反过来，Passport 上没有本地账号对应的成员也记为差异（{@link #passportOnly}）。
     * 未关联的本地账号（skip 的人）只计数提示，不算差异。
     */
    int verify(PrintStream out) {
        Snapshot s = source.snapshot();
        Map<String, LocalRole> roleByKey = new HashMap<>();
        s.roles().forEach(r -> roleByKey.put(roleKey(r.id()), r));
        List<Map<String, Object>> diffs = new ArrayList<>();
        int checked = 0;
        int unlinked = 0;
        for (LocalAccount a : s.accounts()) {
            if (a.idpSubject() == null) {
                unlinked++;
                continue;
            }
            checked++;
            PassportMember m = passport.member(a.idpSubject()).orElse(null);
            if (m == null) {
                diffs.add(diff(a.id(), "membership", "linked", "not_a_member"));
                continue;
            }
            String passportStatus = m.accountEnabled() && "ACTIVE".equals(m.status())
                    ? AdminStatus.ACTIVE.name()
                    : AdminStatus.DISABLED.name();
            if (!passportStatus.equals(a.status())) {
                diffs.add(diff(a.id(), "status", a.status(), passportStatus + " (" + m.status() + ")"));
            }
            if (m.email() == null
                    || !m.email().trim().equalsIgnoreCase(a.email().trim())) {
                diffs.add(diff(a.id(), "email", mask(a.email()), mask(m.email())));
            }
            Set<String> local = new TreeSet<>(permissions.resolve(a.id()));
            Set<String> expectedRoles = new TreeSet<>();
            source.roleIdsOf(a.id()).forEach(id -> expectedRoles.add(roleKey(id)));
            EXTRA_ROLES.forEach((code, key) -> {
                if (local.contains(code)) {
                    expectedRoles.add(key);
                }
            });
            Set<String> actualRoles = new TreeSet<>(list(m.roles()));
            if (!expectedRoles.equals(actualRoles)) {
                diffs.add(diff(a.id(), "roles", expectedRoles, actualRoles));
            }
            Set<String> remote = new TreeSet<>();
            for (String key : actualRoles) {
                LocalRole role = roleByKey.get(key);
                if (role != null) {
                    remote.addAll(role.permissions());
                }
            }
            if (!local.equals(remote)) {
                diffs.add(diff(a.id(), "permissions", minus(local, remote), minus(remote, local)));
            }
        }
        int passportMembers = passportOnly(diffs);
        String presetCheck = presetContentCheck(s, diffs);
        Map<String, Object> verify = new LinkedHashMap<>();
        verify.put("checked", checked);
        verify.put("passportMembers", passportMembers);
        verify.put("unlinked", unlinked);
        verify.put("presetCheck", presetCheck);
        verify.put("differences", diffs);
        Path file = reports.writeReport("verify", s, null, Map.of("verify", verify));
        out.println("verify: checked=" + checked + " passportMembers=" + passportMembers + " unlinked=" + unlinked
                + " differences=" + diffs.size()
                + " presetContent=" + presetCheck);
        for (Map<String, Object> d : diffs) {
            out.println("  account=" + d.get("accountId") + " " + d.get("field") + ": local=" + d.get("local")
                    + " passport=" + d.get("passport"));
        }
        out.println("report: " + file);
        log.info("staff import verify: checked={} differences={}", checked, diffs.size());
        return diffs.isEmpty() ? OK : FAILED;
    }

    /**
     * 两边人数（规格 §8 第 6 步）：翻页取全部 Passport 成员，sub 不是任何本地账号 idp_subject 的记为差异（切换后这些人能进后台，
     * 本地却没有对应的人）。差异里只写 sub 前 8 位。返回 Passport 成员数。
     */
    private int passportOnly(List<Map<String, Object>> diffs) {
        Set<String> linked =
                new HashSet<>(jdbc.sql("SELECT idp_subject FROM admin_account WHERE idp_subject IS NOT NULL")
                        .query(String.class)
                        .list());
        int total = 0;
        for (int page = 0; page < StaffReconcileJob.MAX_PAGES; page++) {
            PassportApi.Page<PassportMember> p = passport.members(null, null, null, page, StaffReconcileJob.PAGE_SIZE);
            for (PassportMember m : p.items()) {
                total++;
                if (!linked.contains(m.sub())) {
                    Map<String, Object> d = new LinkedHashMap<>();
                    d.put("accountId", "-");
                    d.put("field", "passport_only");
                    d.put("local", "none");
                    d.put("passport", "sub=" + prefix(m.sub()) + " status=" + m.status());
                    diffs.add(d);
                }
            }
            if (p.items().isEmpty() || (long) (page + 1) * StaffReconcileJob.PAGE_SIZE >= p.total()) {
                return total;
            }
        }
        throw new PassportCallException(0, "too_many_member_pages", null, null);
    }

    /** 预设角色内容：只含角色的试运行，presetDiffs 任一非空即差异。导入已关闭（404）时跳过。 */
    private String presetContentCheck(Snapshot s, List<Map<String, Object>> diffs) {
        ImportReport roles;
        try {
            roles = passport.importStaff(source.request(s, List.of(), false, false), true);
        } catch (PassportCallException e) {
            if (e.status() == 404) {
                return "skipped (import disabled)";
            }
            throw e;
        }
        int before = diffs.size();
        for (PresetDiff d : list(roles.presetDiffs())) {
            if (!list(d.onlyInProduction()).isEmpty() || !list(d.onlyInCode()).isEmpty()) {
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("accountId", "-");
                m.put("field", "preset:" + d.key());
                m.put("local", list(d.onlyInProduction()));
                m.put("passport", list(d.onlyInCode()));
                diffs.add(m);
            }
        }
        return diffs.size() == before ? "ok" : "differs";
    }

    private static String roleKey(long localId) {
        for (PresetRole p : PresetRoles.ALL) {
            if (p.localId() == localId) {
                return p.key();
            }
        }
        return CUSTOM_ROLE_PREFIX + localId;
    }

    private static Map<String, Object> diff(long accountId, String field, Object local, Object remote) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("accountId", String.valueOf(accountId));
        m.put("field", field);
        m.put("local", local);
        m.put("passport", remote);
        return m;
    }

    private static Set<String> minus(Set<String> a, Set<String> b) {
        Set<String> r = new TreeSet<>(a);
        r.removeAll(b);
        return r;
    }
}
