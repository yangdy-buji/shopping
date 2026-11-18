package com.yuanyuan.spi.runtime.ext;

import com.yuanyuan.bmf.plugin.BusinessPlugin;
import com.yuanyuan.bmf.plugin.EnvEnum;
import com.yuanyuan.bmf.spec.Spi;
import com.yuanyuan.spi.ext.ExecutionPolicy;
import com.yuanyuan.spi.ext.Extension;
import com.yuanyuan.spi.ext.ExtensionMatch;
import com.yuanyuan.spi.ext.ExtensionPoint;
import com.yuanyuan.spi.ext.ExtensionPointSpec;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Supplier;
import org.springframework.aop.support.AopUtils;
import org.springframework.core.annotation.AnnotationUtils;
import org.springframework.util.MultiValueMap;

/**
 * 平台默认包（SPI 规范页「三种包」「现有实现的归属」，平台 SPI 计划 R3）：平台模块里的扩展实现（{@link PlatformExtension} 子类、Spring bean）
 * 留在各自模块，统一注册成这一个业务包，挂在根身份 {@code 2c} 上，随平台构建，不单独打包。经 bmf 执行器沿身份链查找时在根这一级被找到：
 * 子身份上有业务包实现时先用业务包的。R4 的场景包也挂在根身份上（{@link ScenePackages}），与这里的实现合并排序、排在前面。
 *
 * <p>实现依赖业务 bean、业务 bean 依赖执行器，所以实现集在第一次用到时才收集（Spring 装配下由 {@link ExtensionExecutor#afterSingletonsInstantiated}
 * 在单例就绪后触发）。收集时校验，失败即启动失败：实现必须带 {@link Extension} 且实现了声明的扩展点、继承 {@link PlatformExtension}、扩展点是带
 * {@link ExtensionPointSpec} 的接口、表达式合法、同一扩展点上 match + priority 不重复、「取第一个」的扩展点最多一个默认实现（{@code *}）。
 */
public final class PlatformDefaultPackage extends BusinessPlugin {

    /** bmf 业务包名（指标 {@code shop.spi.calls} 的 plugin 标签、并发上限的键）。 */
    public static final String NAME = "platform";

    /** 挂载的身份：根身份。 */
    public static final String ROOT = "2c";

    /** 一个实现及其声明。 */
    record Entry(ExtensionPoint impl, Class<?> implClass, ExtensionMatch match, int priority) {}

    /** 一个扩展点的声明与按执行顺序排好的实现。 */
    record Point(ExtensionPointSpec spec, List<Entry> entries) {}

    private final Supplier<? extends Collection<? extends ExtensionPoint>> source;
    private volatile Map<Class<?>, Point> points;
    private volatile Map<String, Entry> byRunner;
    private volatile Set<Spi> extensions;

    public PlatformDefaultPackage(Supplier<? extends Collection<? extends ExtensionPoint>> source) {
        this.source = source;
        this.name = NAME;
        this.supportedBizCode.add(ROOT);
    }

    /** 立即收集并校验（单测与纯函数入口）。 */
    public static PlatformDefaultPackage of(Collection<? extends ExtensionPoint> impls) {
        PlatformDefaultPackage p = new PlatformDefaultPackage(() -> impls);
        p.points();
        return p;
    }

    /** 实现集不经 bmf 的扫描与 Spring 子容器：由 {@link #source} 提供。 */
    @Override
    public void loadAllSpiExtensions() {
        // 第一次用到时由 points() 收集
    }

    @Override
    protected void doInitialization(EnvEnum env, MultiValueMap<String, String> parameters) {
        // 无额外初始化
    }

    @Override
    public Set<Spi> getAllSpiExtensions() {
        points();
        return extensions;
    }

    /** 扩展点 → 声明与实现；第一次调用时收集并校验。 */
    Map<Class<?>, Point> points() {
        Map<Class<?>, Point> p = points;
        if (p == null) {
            synchronized (this) {
                if (points == null) {
                    build(source.get());
                }
                p = points;
            }
        }
        return p;
    }

    /** bmf 的实现名（实现对象的类名，可能是 CGLIB 代理类）→ 实现，指标与日志用。 */
    Entry entryOf(String runnerName) {
        points();
        return byRunner.get(runnerName);
    }

    private void build(Collection<? extends ExtensionPoint> impls) {
        Map<Class<?>, List<Entry>> grouped = new HashMap<>();
        for (ExtensionPoint impl : impls) {
            Class<?> type = AopUtils.getTargetClass(impl);
            Extension ext = AnnotationUtils.findAnnotation(type, Extension.class);
            if (ext == null) {
                throw new IllegalStateException("extension point implementation without @Extension: " + type.getName());
            }
            Class<? extends ExtensionPoint> point = ext.point();
            if (!point.isInstance(impl)) {
                throw new IllegalStateException(type.getName() + " does not implement " + point.getName());
            }
            if (!(impl instanceof PlatformExtension)) {
                throw new IllegalStateException(
                        type.getName() + " must extend " + PlatformExtension.class.getName() + " (platform SPI R3)");
            }
            grouped.computeIfAbsent(point, k -> new ArrayList<>())
                    .add(new Entry(impl, type, ExtensionMatch.parse(ext.match()), ext.priority()));
        }
        Map<Class<?>, Point> out = new HashMap<>();
        Map<String, Entry> runners = new HashMap<>();
        Set<Spi> all = new LinkedHashSet<>();
        grouped.forEach((point, entries) -> {
            ExtensionPointSpec spec = spec(point);
            validate(point, spec, entries);
            entries.sort(Comparator.comparingInt(Entry::priority)
                    .thenComparing(e -> e.match().sellerScoped())
                    .thenComparing(e -> e.implClass().getName()));
            for (Entry e : entries) {
                PlatformExtension ext = (PlatformExtension) e.impl();
                ext.bind(e.match(), e.priority(), spec, e.implClass().getName());
                runners.put(e.impl().getClass().getName(), e);
                all.add(ext);
            }
            out.put(point, new Point(spec, List.copyOf(entries)));
        });
        this.extensions = Set.copyOf(all);
        this.byRunner = Map.copyOf(runners);
        this.points = Map.copyOf(out);
    }

    static ExtensionPointSpec spec(Class<?> point) {
        ExtensionPointSpec spec = point.getAnnotation(ExtensionPointSpec.class);
        if (spec == null || !point.isInterface()) {
            throw new IllegalStateException(
                    "extension point must be an interface with @ExtensionPointSpec: " + point.getName());
        }
        if (spec.timeoutMs() <= 0) {
            throw new IllegalStateException("@ExtensionPointSpec.timeoutMs must be positive: " + point.getName());
        }
        return spec;
    }

    private static void validate(Class<?> point, ExtensionPointSpec spec, List<Entry> entries) {
        Map<String, Class<?>> seen = new HashMap<>();
        long defaults = 0;
        for (Entry e : entries) {
            Class<?> other = seen.putIfAbsent(e.match() + "#" + e.priority(), e.implClass());
            if (other != null) {
                throw new IllegalStateException("duplicate extension on " + point.getSimpleName() + " (" + e.match()
                        + ", priority " + e.priority() + "): " + other.getName() + ", "
                        + e.implClass().getName());
            }
            defaults += e.match().isDefault() ? 1 : 0;
        }
        if (spec.policy() == ExecutionPolicy.FIRST_MATCH && defaults > 1) {
            throw new IllegalStateException("more than one default extension on " + point.getSimpleName());
        }
    }
}
