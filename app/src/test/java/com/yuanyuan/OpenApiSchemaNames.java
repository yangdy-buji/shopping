package com.yuanyuan;

import io.swagger.v3.oas.annotations.media.Schema;
import java.lang.reflect.Field;
import java.lang.reflect.GenericArrayType;
import java.lang.reflect.Modifier;
import java.lang.reflect.ParameterizedType;
import java.lang.reflect.RecordComponent;
import java.lang.reflect.Type;
import java.lang.reflect.WildcardType;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;

/**
 * 收集接口方法用到的 DTO 类型，按 springdoc 的 schema 名（@Schema(name) 或简单类名）分组。springdoc 按名字去重：两个不同的类同名时后者静默覆盖前者，
 * 生成的 OpenAPI 与前端类型就是错的（曾发生两个 ReportRequest 互相覆盖，变更 iteration-5 #86、#188）。
 */
final class OpenApiSchemaNames {

    private final Map<String, Set<String>> byName = new TreeMap<>();
    private final Set<Class<?>> seen = new HashSet<>();

    /** 登记一个接口的请求或响应类型（递归展开泛型参数、数组、record 组件与字段）。 */
    void add(Type t) {
        if (t instanceof ParameterizedType p) {
            add(p.getRawType());
            for (Type a : p.getActualTypeArguments()) {
                add(a);
            }
        } else if (t instanceof GenericArrayType g) {
            add(g.getGenericComponentType());
        } else if (t instanceof WildcardType w) {
            for (Type u : w.getUpperBounds()) {
                add(u);
            }
        } else if (t instanceof Class<?> c) {
            addClass(c);
        }
    }

    private void addClass(Class<?> c) {
        if (c.isArray()) {
            addClass(c.getComponentType());
            return;
        }
        // 枚举由 springdoc 内联到引用处（不进 components/schemas，没有 enumAsRef），同名不会互相覆盖
        if (!isProjectType(c) || c.isEnum() || !seen.add(c)) {
            return;
        }
        byName.computeIfAbsent(schemaName(c), k -> new TreeSet<>()).add(c.getName());
        if (c.isRecord()) {
            for (RecordComponent rc : c.getRecordComponents()) {
                add(rc.getGenericType());
            }
            return;
        }
        for (Class<?> k = c; k != null && isProjectType(k); k = k.getSuperclass()) {
            for (Field f : k.getDeclaredFields()) {
                if (!Modifier.isStatic(f.getModifiers())) {
                    add(f.getGenericType());
                }
            }
        }
    }

    /** 同名且不是同一个类的 schema：名字 → 类全名。 */
    Map<String, Set<String>> duplicates() {
        Map<String, Set<String>> out = new TreeMap<>();
        byName.forEach((name, classes) -> {
            if (classes.size() > 1) {
                out.put(name, classes);
            }
        });
        return out;
    }

    int size() {
        return seen.size();
    }

    private static String schemaName(Class<?> c) {
        Schema s = c.getAnnotation(Schema.class);
        return s != null && !s.name().isEmpty() ? s.name() : c.getSimpleName();
    }

    private static boolean isProjectType(Class<?> c) {
        return c.getName().startsWith("com.yuanyuan.") && !c.isInterface() && !c.isPrimitive();
    }
}
