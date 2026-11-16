package com.yuanyuan.app.ops;

import static org.assertj.core.api.Assertions.assertThat;

import com.yuanyuan.common.web.auth.RequirePermission;
import com.yuanyuan.user.api.Permissions;
import java.lang.reflect.Method;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;

/** 菜单权限能进页（变更 iteration-5 #344）：列表接口要认菜单权限，否则自定义角色进页即 403。 */
class MenuPermissionAlignmentTest {

    private static final Path MENU = Path.of("..", "frontend", "admin-web", "src", "menu.tsx");
    private static final String PASSPORT_PREFIX = "passport:";
    private static final Pattern MENU_PERMISSION = Pattern.compile("permission:\\s*\"([^\"]+)\"");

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

    /**
     * 菜单（admin-web menu.tsx）引用的权限码都登记在权限点目录 {@link Permissions#ALL}。{@code passport:} 前缀的码除外：PASSPORT 模式下
     * 员工账号与角色两项外链到 Passport 控制台，权限来自 Passport 授权（如 {@code passport:members:manage}），不在本地目录（变更 5-#785）。
     */
    @Test
    void menuPermissionCodesAreInTheCatalog() throws Exception {
        List<String> codes = MENU_PERMISSION
                .matcher(Files.readString(MENU))
                .results()
                .flatMap(m -> Arrays.stream(m.group(1).split("\\|")))
                .filter(code -> !code.startsWith(PASSPORT_PREFIX))
                .toList();
        Set<String> catalog =
                Permissions.ALL.stream().map(Permissions.Definition::code).collect(Collectors.toSet());
        assertThat(codes).isNotEmpty();
        assertThat(codes).allSatisfy(code -> assertThat(catalog).contains(code));
    }
}
