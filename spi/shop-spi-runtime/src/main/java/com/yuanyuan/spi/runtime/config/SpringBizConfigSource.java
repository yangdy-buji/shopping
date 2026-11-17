package com.yuanyuan.spi.runtime.config;

import com.yuanyuan.bmf.config.BizConfigSource;
import com.yuanyuan.spi.BizIdentity;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import org.springframework.boot.context.properties.bind.Bindable;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.core.env.Environment;

/**
 * 从 Spring 配置 {@code shop.biz.identities} 读业务身份配置（SPI 规范页「配置」，平台 SPI 计划 R1 步骤 4）。
 *
 * <p>身份编码带点号：YAML 里直接写 {@code vsmall.2c:} 会被 Spring 拆成嵌套的 {@code vsmall → 2c}，写成 {@code "[vsmall.2c]":} 才是一个键。
 * 两种写法都支持：从 {@code identities} 往下走，遇到段落名（{@link #SECTIONS}）的那一层就是一个身份，路径上的各段按顺序连起来就是编码。
 * Spring 把列表读成以 0、1、2 为键的映射，这里还原成列表。
 */
public final class SpringBizConfigSource implements BizConfigSource {

    /** 身份配置的段落名：能力绑定、身份参数、扩展点选择、场景包（R4）。 */
    public static final Set<String> SECTIONS = Set.of("capabilities", "settings", "extensions", "scenes");

    static final String PREFIX = "shop.biz.identities";

    private final Environment environment;

    public SpringBizConfigSource(Environment environment) {
        this.environment = environment;
    }

    @Override
    public Map<String, Map<String, Object>> load() {
        Map<String, Object> tree = Binder.get(environment)
                .bind(PREFIX, Bindable.mapOf(String.class, Object.class))
                .orElse(Map.of());
        Map<String, Map<String, Object>> identities = new LinkedHashMap<>();
        walk(tree, new ArrayList<>(), identities);
        return identities;
    }

    @Override
    public String name() {
        return "spring:" + PREFIX;
    }

    private static void walk(Map<?, ?> node, List<String> path, Map<String, Map<String, Object>> out) {
        Map<String, Object> sections = new LinkedHashMap<>();
        for (Map.Entry<?, ?> e : node.entrySet()) {
            String key = String.valueOf(e.getKey());
            if (SECTIONS.contains(key)) {
                sections.put(key, normalize(e.getValue()));
                continue;
            }
            List<String> next = new ArrayList<>(path);
            next.addAll(Arrays.asList(key.split("\\.")));
            if (e.getValue() instanceof Map<?, ?> child) {
                walk(child, next, out);
            } else {
                throw new IllegalArgumentException(PREFIX + "." + String.join(".", next)
                        + ": expected an identity with sections " + new java.util.TreeSet<>(SECTIONS));
            }
        }
        if (!sections.isEmpty()) {
            if (path.isEmpty()) {
                throw new IllegalArgumentException(PREFIX + ": sections must be under an identity code");
            }
            String code = BizIdentity.of(String.join(".", path)).code();
            Map<String, Object> existing = out.putIfAbsent(code, sections);
            if (existing != null) {
                existing.putAll(sections);
            }
        }
    }

    /** 还原列表（Spring 把 {@code a[0]、a[1]} 读成键为 0、1 的映射），其余原样递归。 */
    static Object normalize(Object value) {
        if (value instanceof Map<?, ?> map) {
            if (!map.isEmpty()
                    && map.keySet().stream().allMatch(k -> String.valueOf(k).matches("\\d+"))) {
                TreeMap<Integer, Object> ordered = new TreeMap<>();
                map.forEach((k, v) -> ordered.put(Integer.parseInt(String.valueOf(k)), normalize(v)));
                return new ArrayList<>(ordered.values());
            }
            Map<String, Object> copy = new LinkedHashMap<>();
            map.forEach((k, v) -> copy.put(String.valueOf(k), normalize(v)));
            return copy;
        }
        if (value instanceof List<?> list) {
            List<Object> copy = new ArrayList<>(list.size());
            list.forEach(v -> copy.add(normalize(v)));
            return copy;
        }
        return value;
    }
}
