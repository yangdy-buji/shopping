package com.yuanyuan.common.pii;

import java.lang.reflect.RecordComponent;
import java.util.Arrays;
import java.util.Collection;
import java.util.Map;
import java.util.Optional;
import java.util.StringJoiner;
import java.util.stream.Collectors;

/**
 * 把对象转成可安全写日志的字符串：record 的 {@link Pii} 组件按类别掩码；嵌套 record 与集合元素递归处理；其余做 {@link PiiMasker#scrub} 兜底。
 */
public final class PiiRedactor {

    private PiiRedactor() {}

    public static String toLogString(Object value) {
        if (!(value instanceof Record)) {
            return renderValue(value);
        }
        Class<?> type = value.getClass();
        StringJoiner joiner = new StringJoiner(", ", type.getSimpleName() + "[", "]");
        for (RecordComponent component : type.getRecordComponents()) {
            Object componentValue;
            try {
                componentValue = component.getAccessor().invoke(value);
            } catch (ReflectiveOperationException e) {
                componentValue = PiiMasker.REDACTED;
            }
            joiner.add(component.getName() + "=" + render(component, componentValue));
        }
        return joiner.toString();
    }

    private static String render(RecordComponent component, Object componentValue) {
        Pii pii = component.getAnnotation(Pii.class);
        if (componentValue == null) {
            return "null";
        }
        if (pii != null) {
            return PiiMasker.mask(componentValue.toString(), pii.value());
        }
        return renderValue(componentValue);
    }

    /**
     * 未标注的值：record 递归；集合、Map、Optional 逐个元素递归（否则元素 record 的 toString 会带出 {@link Pii} 组件的明文，
     * 姓名与地址无法靠 scrub 兜底）；其余做 scrub。
     */
    private static String renderValue(Object value) {
        return switch (value) {
            case null -> "null";
            case Collection<?> c ->
                c.stream().map(PiiRedactor::renderValue).collect(Collectors.joining(", ", "[", "]"));
            case Map<?, ?> m ->
                m.entrySet().stream()
                        .map(e -> renderValue(e.getKey()) + "=" + renderValue(e.getValue()))
                        .collect(Collectors.joining(", ", "{", "}"));
            case Optional<?> o -> o.map(v -> "Optional[" + renderValue(v) + "]").orElse("Optional.empty");
            case Object[] a -> renderValue(Arrays.asList(a));
            case Record r -> toLogString(r);
            default -> PiiMasker.scrub(value.toString());
        };
    }
}
