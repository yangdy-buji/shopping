package com.yuanyuan.b2b.application;

import com.yuanyuan.common.PageQuery;
import com.yuanyuan.common.PageResult;
import com.yuanyuan.user.api.AdminAccountApi;
import com.yuanyuan.user.api.Permissions;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.springframework.stereotype.Component;

/**
 * B2B 员工：ACTIVE、不是应急账号。权限按本地角色判定——PASSPORT 模式下本地角色表冻结，权限来自令牌（同 agent 经营日报的待定 N3-1）。
 * 有 {@code *} 的管理员既不算业务员也不算主管（不给超级管理员派单、发商机信）。
 */
@Component
class StaffDirectory {

    private static final String ALL = "*";

    private final AdminAccountApi accounts;

    StaffDirectory(AdminAccountApi accounts) {
        this.accounts = accounts;
    }

    record Staff(long id, String email, Set<String> permissions) {

        boolean superAdmin() {
            return permissions.contains(ALL);
        }

        /** 业务员：有商机权限、不是主管。 */
        boolean salesman() {
            return !superAdmin()
                    && permissions.contains(Permissions.B2B_OPPORTUNITY)
                    && !permissions.contains(Permissions.B2B_OPPORTUNITY_LEAD);
        }

        boolean lead() {
            return !superAdmin() && permissions.contains(Permissions.B2B_OPPORTUNITY_LEAD);
        }

        /** 能当负责人（规则指定的可以是超级管理员）。 */
        boolean canOwn() {
            return superAdmin()
                    || permissions.contains(Permissions.B2B_OPPORTUNITY)
                    || permissions.contains(Permissions.B2B_OPPORTUNITY_LEAD);
        }

        @Override
        public String toString() {
            return "Staff[id=" + id + "]";
        }
    }

    /** 某一时刻的员工名单（按 id 升序）。 */
    record Roster(List<Staff> staff) {

        List<Long> salesmen() {
            return staff.stream().filter(Staff::salesman).map(Staff::id).toList();
        }

        List<Staff> leads() {
            return staff.stream().filter(Staff::lead).toList();
        }

        Optional<Staff> owner(long id) {
            return staff.stream().filter(s -> s.id() == id && s.canOwn()).findFirst();
        }
    }

    /** 读库，不要在持有轮转锁时调用。 */
    Roster roster() {
        Set<Long> breakGlass = new HashSet<>();
        accounts.listBreakGlassAccounts().forEach(a -> breakGlass.add(a.accountId()));
        List<Staff> out = new ArrayList<>();
        for (AdminAccountApi.AccountView a : all()) {
            if ("ACTIVE".equals(a.status()) && !breakGlass.contains(a.accountId())) {
                Set<String> permissions = new HashSet<>();
                if (a.roles() != null) {
                    a.roles().stream()
                            .filter(r -> r.permissions() != null)
                            .forEach(r -> permissions.addAll(r.permissions()));
                }
                out.add(new Staff(a.accountId(), a.loginEmail(), Set.copyOf(permissions)));
            }
        }
        out.sort(Comparator.comparingLong(Staff::id));
        return new Roster(List.copyOf(out));
    }

    /** 员工显示名（含已停用的）：没有姓名用登录邮箱。 */
    Map<Long, String> names() {
        Map<Long, String> out = new HashMap<>();
        for (AdminAccountApi.AccountView a : all()) {
            out.put(a.accountId(), a.name() == null || a.name().isBlank() ? a.loginEmail() : a.name());
        }
        return out;
    }

    private List<AdminAccountApi.AccountView> all() {
        List<AdminAccountApi.AccountView> out = new ArrayList<>();
        for (int page = 1; ; page++) {
            PageResult<AdminAccountApi.AccountView> p = accounts.listAccounts(new PageQuery(page, PageQuery.MAX_SIZE));
            out.addAll(p.items());
            if (p.items().size() < PageQuery.MAX_SIZE || (long) page * PageQuery.MAX_SIZE >= p.total()) {
                return out;
            }
        }
    }
}
