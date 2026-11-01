package com.yuanyuan.user.application;

import com.yuanyuan.user.infrastructure.AdminRoleMapper;
import com.yuanyuan.user.infrastructure.AdminRoleRow;
import com.yuanyuan.user.infrastructure.RbacMapper;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import org.springframework.stereotype.Component;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

/** 员工的权限点 = 所有角色权限点的并集；登录时写入会话，角色变更时清除其会话使之重新登录。 */
@Component
class AdminPermissions {

    private static final TypeReference<List<String>> LIST = new TypeReference<>() {};

    private final RbacMapper rbac;
    private final AdminRoleMapper roles;
    private final JsonMapper json;

    AdminPermissions(RbacMapper rbac, AdminRoleMapper roles, JsonMapper json) {
        this.rbac = rbac;
        this.roles = roles;
        this.json = json;
    }

    Set<String> resolve(long accountId) {
        Set<String> result = new LinkedHashSet<>();
        List<Long> roleIds = rbac.roleIdsOf(accountId);
        if (roleIds.isEmpty()) {
            return result;
        }
        for (AdminRoleRow r : roles.selectByIds(roleIds)) {
            result.addAll(parse(r.permissions));
        }
        return result;
    }

    List<String> parse(String permissionsJson) {
        return permissionsJson == null ? List.of() : json.readValue(permissionsJson, LIST);
    }

    String toJson(Set<String> codes) {
        return json.writeValueAsString(codes);
    }
}
