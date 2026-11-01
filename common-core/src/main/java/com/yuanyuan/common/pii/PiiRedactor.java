package com.yuanyuan.common.pii;

import java.lang.reflect.RecordComponent;
import java.util.StringJoiner;

/**
 * 把对象转成可安全写日志的字符串：record 的 {@link Pii} 组件按类别掩码，其余 String 组件做 {@link PiiMasker#scrub} 兜底。
 */
public final class PiiRedactor {

    private PiiRedactor() {}

    public static String toLogString(Object value) {
        if (value == null) {
            return "null";
        }
        if (value instanceof CharSequence cs) {
            return PiiMasker.scrub(cs.toString());
        }
        Class<?> type = value.getClass();
        if (!type.isRecord()) {
            return PiiMasker.scrub(value.toString());
        }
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
        if (componentValue.getClass().isRecord()) {
            return toLogString(componentValue);
        }
        return PiiMasker.scrub(componentValue.toString());
    }
}
