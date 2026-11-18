package com.yuanyuan.spi.runtime.ext;

import com.yuanyuan.spi.BizIdentity;
import com.yuanyuan.spi.scene.ScenePlugin;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 业务身份上启用的场景与场景先后（平台 SPI 计划 R4，变更 platform-spi #263、#265）。
 *
 * <ul>
 *   <li>{@code shop.biz.identities.<身份>.scenes: [gift, oversize, -lithium]}：沿身份树继承——从根到当前身份逐级应用，写编码即启用、
 *       {@code -<编码>} 即停用（只影响该身份及其子身份）。这是对「列表整体替换」合并规则的例外：按身份树合并后的视图里子身份的列表会整个替换父身份的，
 *       一个 {@code [-gift]} 就会把其他场景一起丢掉，所以这里读每个身份自己写的那一层（{@code BizConfigSource.load()} 的原始段落）再逐级叠加。
 *   <li>{@code shop.spi.scene-order.<扩展点简名或全名>: [a, b]}：该扩展点上场景的先后，靠前的先执行；两个场景包在同一个「取第一个」扩展点上都有
 *       实现且可能在同一身份上同时启用时必须声明（{@link ScenePackages} 启动校验）。
 * </ul>
 */
public final class SceneSettings {

    /** 身份配置里的段落名。 */
    static final String SECTION = "scenes";

    private final Map<String, List<String>> declared;
    private final Map<String, List<String>> order;
    private final Map<String, Set<String>> effective = new ConcurrentHashMap<>();

    private SceneSettings(Map<String, List<String>> declared, Map<String, List<String>> order) {
        this.declared = declared;
        this.order = order;
    }

    /** 没有任何场景启用。 */
    public static SceneSettings none() {
        return of(Map.of(), Map.of());
    }

    /**
     * @param scenesByIdentity 身份编码 → 这一层写的场景列表（含 {@code -<编码>}）
     * @param order 扩展点简名或全名 → 场景先后
     */
    public static SceneSettings of(Map<String, List<String>> scenesByIdentity, Map<String, List<String>> order) {
        Map<String, List<String>> declared = new LinkedHashMap<>();
        scenesByIdentity.forEach((identity, scenes) -> {
            String code = BizIdentity.of(identity).code();
            List<String> items = new ArrayList<>();
            for (String raw : scenes == null ? List.<String>of() : scenes) {
                String item = raw == null ? "" : raw.trim();
                String scene = item.startsWith("-") ? item.substring(1) : item;
                if (!ScenePlugin.SCENE_CODE.matcher(scene).matches()) {
                    throw new IllegalArgumentException("shop.biz.identities." + code + ".scenes: invalid scene code '"
                            + raw + "' (lowercase letters, digits and hyphens; -<code> disables)");
                }
                items.add(item);
            }
            declared.put(code, List.copyOf(items));
        });
        Map<String, List<String>> orders = new LinkedHashMap<>();
        order.forEach((point, scenes) -> {
            List<String> list = scenes == null ? List.of() : List.copyOf(scenes);
            if (new LinkedHashSet<>(list).size() != list.size()) {
                throw new IllegalArgumentException("shop.spi.scene-order." + point + " lists a scene twice: " + list);
            }
            orders.put(point, list);
        });
        return new SceneSettings(Collections.unmodifiableMap(declared), Collections.unmodifiableMap(orders));
    }

    /**
     * 从配置源的原始段落读（{@code BizConfigSource.load()}：身份编码 → 段落名 → 值；不是按身份树合并后的视图）。
     */
    public static SceneSettings fromIdentities(
            Map<String, Map<String, Object>> identities, Map<String, List<String>> order) {
        Map<String, List<String>> scenes = new LinkedHashMap<>();
        identities.forEach((identity, sections) -> {
            Object value = sections == null ? null : sections.get(SECTION);
            if (value == null) {
                return;
            }
            if (!(value instanceof List<?> list)) {
                throw new IllegalArgumentException(
                        "shop.biz.identities." + identity + ".scenes must be a list of scene codes: " + value);
            }
            List<String> items = new ArrayList<>();
            list.forEach(v -> items.add(String.valueOf(v)));
            scenes.put(identity, items);
        });
        return of(scenes, order);
    }

    /** 这个身份上启用的场景（沿身份树从根到自己逐级叠加）。 */
    public Set<String> enabled(BizIdentity identity) {
        return effective.computeIfAbsent(identity.code(), code -> {
            List<BizIdentity> chain = new ArrayList<>(identity.chain());
            Collections.reverse(chain);
            Set<String> out = new LinkedHashSet<>();
            for (BizIdentity level : chain) {
                for (String item : declared.getOrDefault(level.code(), List.of())) {
                    if (item.startsWith("-")) {
                        out.remove(item.substring(1));
                    } else {
                        out.add(item);
                    }
                }
            }
            return Collections.unmodifiableSet(out);
        });
    }

    /** 写了 {@code scenes} 的身份。 */
    public Set<String> identities() {
        return declared.keySet();
    }

    /** 配置里出现过的场景编码（含停用项）。 */
    public Set<String> referencedScenes() {
        Set<String> out = new TreeSet<>();
        declared.values().forEach(list -> list.forEach(i -> out.add(i.startsWith("-") ? i.substring(1) : i)));
        return out;
    }

    /** 需要判定冲突的身份：写了 {@code scenes} 的身份及其根（没写的身份与最近的写了的祖先启用相同的集合）。 */
    Set<BizIdentity> identitiesToCheck() {
        Set<BizIdentity> out = new LinkedHashSet<>();
        for (String code : declared.keySet()) {
            BizIdentity id = BizIdentity.of(code);
            out.add(id);
            List<BizIdentity> chain = id.chain();
            out.add(chain.get(chain.size() - 1));
        }
        return out;
    }

    /** 场景实现挂载的根身份：写了 {@code scenes} 的身份所在的根；都没写时为 {@code 2c}。 */
    Set<String> roots() {
        Set<String> out = new TreeSet<>();
        for (BizIdentity id : identitiesToCheck()) {
            if (id.isRoot()) {
                out.add(id.code());
            }
        }
        if (out.isEmpty()) {
            out.add(PlatformDefaultPackage.ROOT);
        }
        return out;
    }

    /** 该扩展点上声明的场景先后（按全名或简名查）；没有声明时为空。 */
    public List<String> orderFor(Class<?> point) {
        List<String> byName = order.get(point.getName());
        if (byName != null) {
            return byName;
        }
        return order.getOrDefault(point.getSimpleName(), List.of());
    }
}
