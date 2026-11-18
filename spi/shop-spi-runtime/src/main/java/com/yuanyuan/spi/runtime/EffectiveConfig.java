package com.yuanyuan.spi.runtime;

import com.yuanyuan.bmf.config.BizConfigSnapshot;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

/**
 * 业务身份合并后的配置逐项来源（管理后台「扩展与接入」只读展示，平台 SPI 计划 R6，变更 platform-spi #274）。
 *
 * <p>与 bmf {@code BizConfigMerger} 同一套合并规则：从根到当前身份逐层覆盖；两边都是 Map 时按键合并；列表、标量整体替换；
 * 某层把键写成 null 表示去掉继承来的这一项。这里把合并结果展开成叶子路径（点号连接），每一项带上最后写它的身份。
 */
public final class EffectiveConfig {

    private EffectiveConfig() {}

    /**
     * @param path 点号连接的键路径，如 {@code capabilities.payment.providers}
     * @param value 叶子值：列表用逗号连接，标量为字符串
     * @param from 这一项取自哪个身份（当前身份自己声明的即为它自己）
     */
    public record Entry(String path, String value, String from) {}

    public static List<Entry> explain(BizConfigSnapshot snapshot, String identity) {
        List<String> chain = snapshot.chain(identity);
        Map<String, Entry> leaves = new LinkedHashMap<>();
        for (int i = chain.size() - 1; i >= 0; i--) {
            String level = chain.get(i);
            apply(leaves, "", snapshot.declared(level), level);
        }
        return List.copyOf(leaves.values());
    }

    private static void apply(Map<String, Entry> leaves, String prefix, Map<?, ?> declared, String from) {
        declared.forEach((k, v) -> {
            String path = prefix + k;
            if (v == null) {
                removeSubtree(leaves, path);
            } else if (v instanceof Map<?, ?> map) {
                // 覆盖一个原本是标量或列表的键：先去掉旧值
                leaves.remove(path);
                if (map.isEmpty()) {
                    return;
                }
                apply(leaves, path + ".", map, from);
            } else {
                removeSubtree(leaves, path);
                leaves.put(path, new Entry(path, text(v), from));
            }
        });
    }

    private static void removeSubtree(Map<String, Entry> leaves, String path) {
        leaves.remove(path);
        List<String> nested = new ArrayList<>();
        for (String key : leaves.keySet()) {
            if (key.startsWith(path + ".")) {
                nested.add(key);
            }
        }
        nested.forEach(leaves::remove);
    }

    private static String text(Object v) {
        if (v instanceof List<?> list) {
            return list.stream().map(String::valueOf).collect(Collectors.joining(","));
        }
        return String.valueOf(v);
    }
}
