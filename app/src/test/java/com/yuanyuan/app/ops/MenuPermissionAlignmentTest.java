package com.yuanyuan.app.ops;

import static org.assertj.core.api.Assertions.assertThat;

import com.yuanyuan.common.web.auth.RequirePermission;
import com.yuanyuan.user.api.Permissions;
import java.lang.reflect.Method;
import org.junit.jupiter.api.Test;

/** 菜单权限能进页（变更 iteration-5 #344）：列表接口要认菜单权限，否则自定义角色进页即 403。 */
class MenuPermissionAlignmentTest {

    private static String[] permissionsOf(String className, String method) throws Exception {
        Class<?> c = Class.forName(className);
        for (Method m : c.getDeclaredMethods()) {
            if (m.getName().equals(method) && m.isAnnotationPresent(RequirePermission.class)) {
                return m.getAnnotation(RequirePermission.class).value();
            }
        }
        throw new AssertionError(method);
    }

    @Test
    void warehouseListAcceptsTheWarehouseMenuPermission() throws Exception {
        assertThat(permissionsOf("com.yuanyuan.web.admin.inventory.InventoryAdminController", "warehouses"))
                .contains(Permissions.INVENTORY_WAREHOUSE, Permissions.INVENTORY_ADJUST);
    }

    @Test
    void caseQueueAcceptsTheComplaintMenuPermissions() throws Exception {
        assertThat(permissionsOf("com.yuanyuan.web.admin.cs.CsAdminController", "queue"))
                .contains(Permissions.CS_CASE, Permissions.CS_COMPLAINT, Permissions.CS_IP_NOTICE);
    }
}
