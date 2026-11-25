package com.yuanyuan.chat.application;

import com.yuanyuan.common.PageQuery;
import com.yuanyuan.common.PageResult;
import com.yuanyuan.user.api.AdminAccountApi;
import com.yuanyuan.user.api.Permissions;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.springframework.stereotype.Component;

/**
 * 收“留言待处理”邮件的员工：ACTIVE、不是应急账号、有邮箱。先坐席（chat:agent），一个都没有才给管理（chat:manage）；
 * 超级管理员（*）不收。权限按本地角色判定（口径同 b2b 的员工名单）。
 */
@Component
class ChatStaff {

    private static final String ALL = "*";

    private final AdminAccountApi accounts;

    ChatStaff(AdminAccountApi accounts) {
        this.accounts = accounts;
    }

    record Staff(long id, String email) {

        @Override
        public String toString() {
            return "Staff[id=" + id + "]";
        }
    }

    List<Staff> mailTo() {
        Set<Long> breakGlass = new HashSet<>();
        accounts.listBreakGlassAccounts().forEach(a -> breakGlass.add(a.accountId()));
        List<Staff> agents = new ArrayList<>();
        List<Staff> managers = new ArrayList<>();
        for (int page = 1; ; page++) {
            PageResult<AdminAccountApi.AccountView> p = accounts.listAccounts(new PageQuery(page, PageQuery.MAX_SIZE));
            for (AdminAccountApi.AccountView a : p.items()) {
                if (!"ACTIVE".equals(a.status())
                        || breakGlass.contains(a.accountId())
                        || a.loginEmail() == null
                        || a.loginEmail().isBlank()) {
                    continue;
                }
                Set<String> permissions = new HashSet<>();
                if (a.roles() != null) {
                    a.roles().stream()
                            .filter(r -> r.permissions() != null)
                            .forEach(r -> permissions.addAll(r.permissions()));
                }
                if (permissions.contains(ALL)) {
                    continue;
                }
                Staff s = new Staff(a.accountId(), a.loginEmail());
                if (permissions.contains(Permissions.CHAT_AGENT)) {
                    agents.add(s);
                } else if (permissions.contains(Permissions.CHAT_MANAGE)) {
                    managers.add(s);
                }
            }
            if (p.items().size() < PageQuery.MAX_SIZE || (long) page * PageQuery.MAX_SIZE >= p.total()) {
                break;
            }
        }
        return agents.isEmpty() ? managers : agents;
    }
}
