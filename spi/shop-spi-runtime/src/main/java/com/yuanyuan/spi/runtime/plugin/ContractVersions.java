package com.yuanyuan.spi.runtime.plugin;

import com.yuanyuan.spi.SpiContract;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;

/**
 * 契约版本范围校验（SPI 规范页「版本与兼容」「生命周期 1. 发现」）：包在清单里声明 {@code shop-spi-<能力>:<范围>}，
 * 范围用 Maven 写法（{@code [1.0,2.0)}、{@code [1.0,)}、{@code 1.0} 表示至少 1.0）；实现的契约带 {@link SpiContract}。
 * 没有声明某个契约的范围时不拦（R5 的 TCK 与门禁要求必须声明）。
 */
final class ContractVersions {

    private ContractVersions() {}

    /** 实现类实现的所有契约（带 {@link SpiContract} 的接口，含继承来的）。 */
    static Set<Class<?>> contractsOf(Class<?> type) {
        Set<Class<?>> out = new LinkedHashSet<>();
        Deque<Class<?>> todo = new ArrayDeque<>();
        for (Class<?> c = type; c != null; c = c.getSuperclass()) {
            todo.addAll(List.of(c.getInterfaces()));
        }
        while (!todo.isEmpty()) {
            Class<?> i = todo.pop();
            if (i.isAnnotationPresent(SpiContract.class)) {
                out.add(i);
            }
            todo.addAll(List.of(i.getInterfaces()));
        }
        return out;
    }

    /** 不满足时返回原因。 */
    static Optional<String> check(List<String> spiRequires, Class<?> contract) {
        SpiContract spec = contract.getAnnotation(SpiContract.class);
        String artifact = "shop-spi-" + spec.capability();
        for (String requirement : spiRequires) {
            int colon = requirement.indexOf(':');
            if (colon <= 0 || !requirement.substring(0, colon).trim().equals(artifact)) {
                continue;
            }
            String range = requirement.substring(colon + 1).trim();
            if (!inRange(spec.version(), range)) {
                return Optional.of(contract.getSimpleName() + " " + spec.version() + " is outside " + requirement);
            }
        }
        return Optional.empty();
    }

    static boolean inRange(String version, String range) {
        if (!range.startsWith("[") && !range.startsWith("(")) {
            return compare(version, range) >= 0;
        }
        boolean lowerInclusive = range.startsWith("[");
        boolean upperInclusive = range.endsWith("]");
        String body = range.substring(1, range.length() - 1);
        int comma = body.indexOf(',');
        if (comma < 0) {
            return compare(version, body.trim()) == 0;
        }
        String lower = body.substring(0, comma).trim();
        String upper = body.substring(comma + 1).trim();
        if (!lower.isEmpty()) {
            int c = compare(version, lower);
            if (c < 0 || (c == 0 && !lowerInclusive)) {
                return false;
            }
        }
        if (!upper.isEmpty()) {
            int c = compare(version, upper);
            return c < 0 || (c == 0 && upperInclusive);
        }
        return true;
    }

    static int compare(String a, String b) {
        String[] x = a.split("\\.");
        String[] y = b.split("\\.");
        for (int i = 0; i < Math.max(x.length, y.length); i++) {
            int xi = i < x.length ? Integer.parseInt(x[i].trim()) : 0;
            int yi = i < y.length ? Integer.parseInt(y[i].trim()) : 0;
            if (xi != yi) {
                return Integer.compare(xi, yi);
            }
        }
        return 0;
    }
}
