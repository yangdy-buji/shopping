package com.yuanyuan.spi.supply;

import com.yuanyuan.spi.SpiException;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 标准模型的构造校验。包构造的模型（结果、视图、事件）校验失败也抛 {@link SpiException}（请求非法）：运行时会把包抛出的其他运行时异常一律
 * 当成结果未知（platform-spi #205），而模型不合法是缺陷，不应触发对账重试。
 */
final class Models {

    private Models() {}

    static SpiException invalid(String message) {
        return SpiException.invalidRequest(SupplyReasons.MODEL_INVALID, message);
    }

    static <T> T required(T value, String name) {
        if (value == null) {
            throw invalid(name + " is required");
        }
        return value;
    }

    static String text(String value, String name) {
        if (value == null || value.isBlank()) {
            throw invalid(name + " is required");
        }
        return value;
    }

    static String orEmpty(String value) {
        return value == null ? "" : value;
    }

    static Map<String, String> attrs(Map<String, String> attributes) {
        return attributes == null ? Map.of() : Map.copyOf(attributes);
    }

    static <T> List<T> list(List<T> values) {
        return values == null ? List.of() : List.copyOf(values);
    }

    static <T> List<T> nonEmpty(List<T> values, String name) {
        List<T> copy = list(values);
        if (copy.isEmpty()) {
            throw invalid(name + " must not be empty");
        }
        return copy;
    }

    static <T> Set<T> set(Set<T> values) {
        return values == null ? Set.of() : Set.copyOf(values);
    }

    static int positive(int value, String name) {
        if (value <= 0) {
            throw invalid(name + " must be positive");
        }
        return value;
    }

    /** 只露出最后 {@code keep} 个字符。 */
    static String mask(String value, int keep) {
        if (value == null || value.isEmpty()) {
            return "";
        }
        if (value.length() <= keep) {
            return "*".repeat(value.length());
        }
        return "*".repeat(Math.min(4, value.length() - keep)) + value.substring(value.length() - keep);
    }
}
