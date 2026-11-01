package com.yuanyuan.inventory.application;

import static org.assertj.core.api.Assertions.assertThat;

import com.yuanyuan.inventory.api.StockApi;
import com.yuanyuan.inventory.api.WarehouseAdminApi;
import java.lang.reflect.Method;
import java.util.Arrays;
import java.util.List;
import org.junit.jupiter.api.Test;

/** 契约里抛 UnsupportedOperationException 的 default 方法必须全部由实现类覆盖（迭代 2 切片 1）。 */
class ContractCoverageTest {

    static List<String> notOverridden(Class<?> api, Class<?> impl) {
        return Arrays.stream(api.getMethods())
                .filter(Method::isDefault)
                .filter(m -> {
                    try {
                        return impl.getDeclaredMethod(m.getName(), m.getParameterTypes()) == null;
                    } catch (NoSuchMethodException e) {
                        return true;
                    }
                })
                .map(Method::getName)
                .toList();
    }

    @Test
    void warehouseAdminServiceOverridesAllDefaults() {
        assertThat(Arrays.stream(WarehouseAdminApi.class.getMethods()).filter(Method::isDefault))
                .hasSizeGreaterThanOrEqualTo(10);
        assertThat(notOverridden(WarehouseAdminApi.class, WarehouseAdminService.class))
                .isEmpty();
    }

    @Test
    void stockOrderServiceOverridesAllDefaults() {
        assertThat(Arrays.stream(StockApi.class.getMethods()).filter(Method::isDefault))
                .isNotEmpty();
        assertThat(notOverridden(StockApi.class, StockOrderService.class)).isEmpty();
    }
}
