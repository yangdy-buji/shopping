package com.yuanyuan.inventory.application;

import static org.assertj.core.api.Assertions.assertThat;

import com.yuanyuan.inventory.api.StockApi;
import java.lang.reflect.Method;
import java.util.Arrays;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * 契约里的 default 方法必须全部由实现类覆盖（迭代 2 切片 1）。
 * WarehouseAdminApi 的方法已全部改为抽象（review 2026-12-19 Q-01），由编译期保证，不再在这里检查。
 */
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
    void stockOrderServiceOverridesAllDefaults() {
        assertThat(Arrays.stream(StockApi.class.getMethods()).filter(Method::isDefault))
                .isNotEmpty();
        assertThat(notOverridden(StockApi.class, StockOrderService.class)).isEmpty();
    }
}
