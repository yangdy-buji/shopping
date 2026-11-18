package com.yuanyuan.spi.runtime.ext;

import com.yuanyuan.bmf.BmfInvoker;
import com.yuanyuan.bmf.plugin.BusinessPlugin;
import com.yuanyuan.bmf.plugin.EnvEnum;
import com.yuanyuan.bmf.spec.BizInstance;
import com.yuanyuan.bmf.spec.Spi;
import com.yuanyuan.spi.BizContext;
import com.yuanyuan.spi.BizIdentity;
import com.yuanyuan.spi.ext.ExecutionPolicy;
import com.yuanyuan.spi.ext.Extension;
import com.yuanyuan.spi.ext.ExtensionMatch;
import com.yuanyuan.spi.ext.ExtensionPoint;
import com.yuanyuan.spi.ext.ExtensionPointSpec;
import com.yuanyuan.spi.runtime.SpiBizInstance;
import com.yuanyuan.spi.scene.SceneExtension;
import com.yuanyuan.spi.scene.ScenePlugin;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.BooleanSupplier;
import java.util.function.Predicate;
import org.springframework.core.annotation.AnnotationUtils;
import org.springframework.util.MultiValueMap;

/**
 * 场景包（SPI 规范页「三种包 · 场景包」，平台 SPI 计划 R4，变更 platform-spi #260–#268）：把已加载的场景包按配置挂到运行时上。
 *
 * <ul>
 *   <li><b>挂载</b>：每个场景包由一个运行时侧的业务包代表（名字 = 包 code，类加载器 = 包的加载器），挂在根身份上（同平台默认包），bmf 沿身份链查找到
 *       根这一级时与平台默认实现合并排序。子身份上的业务包命中时按 bmf「找到即停」不再到根，场景实现与平台实现都不执行（业务包优先）。
 *   <li><b>启用</b>：实现是否选中按原请求判定——包仍是 ACTIVE（R6 停用后立即不再选中）、该场景在请求的业务身份上启用（{@link SceneSettings}）、
 *       场景的识别规则任一成立、实现自己的 {@code @Extension} 条件成立。
 *   <li><b>顺序</b>：场景实现排在平台默认实现之前；场景之间先按 {@code shop.spi.scene-order} 声明的先后，再按 priority（{@link ExtensionOrdering}）。
 *   <li><b>启动校验</b>（失败即启动失败）：配置引用的场景都有已加载的场景包、场景编码不重复；两个场景包在同一个「取第一个」扩展点上都有实现、在同一
 *       业务身份上同时启用、且没有在 {@code shop.spi.scene-order.<扩展点>} 里都声明先后时，指出是哪两个。「全部执行」「归并」类扩展点不受影响。
 * </ul>
 * 场景包自身的结构校验（{@link #read}）在加载时做，不合格的包标为 FAILED（不连坐其他包）。
 */
public final class ScenePackages {

    /** 一个场景包里的一个实现。 */
    public record Impl(
            SceneExtension extension,
            Class<?> implClass,
            Class<? extends ExtensionPoint> point,
            ExtensionPointSpec spec,
            ExtensionMatch match,
            int priority) {}

    /** 一个已加载的场景包。 */
    public record Scene(
            String packageCode,
            String sceneCode,
            List<ExtensionMatch> recognition,
            List<Impl> impls,
            ClassLoader loader,
            BooleanSupplier active) {

        /** 识别规则任一成立。 */
        public boolean recognizes(BizContext biz) {
            for (ExtensionMatch m : recognition) {
                if (m.matches(biz)) {
                    return true;
                }
            }
            return false;
        }

        boolean implementsPoint(Class<?> point) {
            return impls.stream().anyMatch(i -> i.point() == point);
        }
    }

    private static final ScenePackages NONE = new ScenePackages(SceneSettings.none(), List.of());

    private final SceneSettings settings;
    private final List<Scene> scenes;
    private final List<BusinessPlugin> plugins;
    private final Map<String, MountedScene> mounted = new java.util.concurrent.ConcurrentHashMap<>();
    private final Map<String, PlatformDefaultPackage.Entry> byRunner = new java.util.concurrent.ConcurrentHashMap<>();
    private final Map<Class<?>, ExtensionPointSpec> points;
    private volatile Runnable selectionInvalidator = () -> {};

    public ScenePackages(SceneSettings settings, List<Scene> scenes) {
        this.settings = settings;
        this.scenes = List.copyOf(scenes);
        validateCodes();
        Map<Class<?>, ExtensionPointSpec> specs = new LinkedHashMap<>();
        List<BusinessPlugin> out = new ArrayList<>();
        Set<String> roots = settings.roots();
        for (Scene scene : this.scenes) {
            Set<Spi> extensions = bindAll(scene);
            scene.impls().forEach(impl -> specs.put(impl.point(), impl.spec()));
            MountedScene m = new MountedScene(scene, roots, extensions);
            mounted.put(scene.packageCode(), m);
            out.add(m);
        }
        validateConflicts();
        this.plugins = List.copyOf(out);
        this.points = Collections.unmodifiableMap(specs);
    }

    private Set<Spi> bindAll(Scene scene) {
        Set<Spi> extensions = new LinkedHashSet<>();
        for (Impl impl : scene.impls()) {
            bind(scene, impl);
            extensions.add(impl.extension());
            byRunner.put(
                    impl.extension().getClass().getName(),
                    new PlatformDefaultPackage.Entry(
                            (ExtensionPoint) impl.extension(), impl.implClass(), impl.match(), impl.priority()));
        }
        return extensions;
    }

    /** bmf 按业务包缓存「按扩展点类型筛好的实现」：换了实现后由它清掉（运行时装配时给出调用器的 ExtensionLoader）。 */
    public void onRemount(Runnable invalidator) {
        this.selectionInvalidator = invalidator == null ? () -> {} : invalidator;
    }

    /**
     * 包被停用后重新启用（R6）：插件管理会关掉旧的类加载器、重新加载出新的实现实例，这里把新实现绑定并换进已挂载的业务包，再清掉 bmf 的筛选缓存。
     * 场景编码与扩展点须与启动时相同（同一版本的包），否则拒绝（该包保持停用）。
     */
    public void remount(Scene scene) {
        MountedScene m = mounted.get(scene.packageCode());
        Scene before = scenes.stream()
                .filter(s -> s.packageCode().equals(scene.packageCode()))
                .findFirst()
                .orElse(null);
        if (m == null || before == null) {
            return; // 启动时没有挂载（未被配置引用的新包不会出现在这里：包只在启动时加载）
        }
        if (!before.sceneCode().equals(scene.sceneCode()) || !points(before).equals(points(scene))) {
            throw new IllegalStateException("scene package " + scene.packageCode()
                    + " changed its scene code or extension points since startup");
        }
        m.replace(scene, bindAll(scene));
        selectionInvalidator.run();
    }

    private static Set<String> points(Scene s) {
        Set<String> out = new TreeSet<>();
        s.impls().forEach(i -> out.add(i.point().getName()));
        return out;
    }

    /** 没有场景包。 */
    public static ScenePackages none() {
        return NONE;
    }

    /**
     * 单测与纯函数入口：直接用场景包的声明（不经包目录与类加载隔离）。插件未初始化时在这里初始化（bmf 实例化实现）。
     */
    public static ScenePackages of(SceneSettings settings, List<? extends ScenePlugin> plugins) {
        List<Scene> scenes = new ArrayList<>();
        for (ScenePlugin p : plugins) {
            scenes.add(read(p.getName(), List.of(p), p.getClass().getClassLoader(), () -> true));
        }
        return new ScenePackages(settings, scenes);
    }

    /**
     * 读一个场景包并做结构校验（加载时调用，失败抛 {@link IllegalStateException}，该包标为 FAILED）：恰好一个 {@link ScenePlugin}；场景编码合法、
     * 识别规则非空且能解析；实现都是 {@link SceneExtension}、带 {@link Extension}、实现了声明的扩展点；扩展点是 {@code com.yuanyuan.spi} 下带
     * {@link ExtensionPointSpec} 的接口（共享白名单，平台与包看到的是同一个接口）；priority 在范围内；同一扩展点上 match + priority 不重复。
     */
    public static Scene read(
            String packageCode, List<BusinessPlugin> plugins, ClassLoader loader, BooleanSupplier active) {
        List<ScenePlugin> declared = plugins.stream()
                .filter(ScenePlugin.class::isInstance)
                .map(ScenePlugin.class::cast)
                .toList();
        if (declared.size() != 1) {
            throw new IllegalStateException("scene package " + packageCode + " must declare exactly one "
                    + ScenePlugin.class.getSimpleName() + ", found " + declared.size());
        }
        ScenePlugin plugin = declared.get(0);
        String scene = plugin.sceneCode();
        if (!ScenePlugin.SCENE_CODE.matcher(scene).matches()) {
            throw new IllegalStateException("scene package " + packageCode + ": invalid scene code " + scene);
        }
        if (plugin.recognition().isEmpty()) {
            throw new IllegalStateException("scene package " + packageCode + ": recognition rules are required");
        }
        List<ExtensionMatch> recognition = new ArrayList<>();
        for (String expression : plugin.recognition()) {
            recognition.add(ExtensionMatch.parse(expression));
        }
        plugin.initialize(EnvEnum.UNKNOWN, parameters());
        Set<Spi> all = plugin.getAllSpiExtensions();
        Collection<Spi> extensions = all == null ? List.of() : all;
        if (extensions.size() != plugin.extensionClasses().size()) {
            throw new IllegalStateException("scene package " + packageCode + ": expected "
                    + plugin.extensionClasses().size() + " extensions, bmf created " + extensions.size());
        }
        List<Impl> impls = new ArrayList<>();
        Map<String, Class<?>> seen = new HashMap<>();
        for (Spi spi : extensions) {
            Class<?> type = spi.getClass();
            if (!(spi instanceof SceneExtension ext)) {
                throw new IllegalStateException(type.getName() + " in scene package " + packageCode + " must extend "
                        + SceneExtension.class.getName());
            }
            Extension annotation = AnnotationUtils.findAnnotation(type, Extension.class);
            if (annotation == null) {
                throw new IllegalStateException("scene extension without @Extension: " + type.getName());
            }
            Class<? extends ExtensionPoint> point = annotation.point();
            if (!point.isInstance(spi)) {
                throw new IllegalStateException(type.getName() + " does not implement " + point.getName());
            }
            if (!point.getName().startsWith("com.yuanyuan.spi.")) {
                throw new IllegalStateException("extension point " + point.getName()
                        + " implemented by a package must be a contract under com.yuanyuan.spi");
            }
            ExtensionPointSpec spec = PlatformDefaultPackage.spec(point);
            ExtensionMatch match = ExtensionMatch.parse(annotation.match());
            if (annotation.priority() < 0 || annotation.priority() >= ExtensionOrdering.MAX_SCENE_PRIORITY) {
                throw new IllegalStateException(type.getName() + ": scene extension priority must be in [0, "
                        + ExtensionOrdering.MAX_SCENE_PRIORITY + ")");
            }
            Class<?> other = seen.putIfAbsent(point.getName() + "|" + match + "#" + annotation.priority(), type);
            if (other != null) {
                throw new IllegalStateException("duplicate extension on " + point.getSimpleName() + " (" + match
                        + ", priority " + annotation.priority() + "): " + other.getName() + ", " + type.getName());
            }
            impls.add(new Impl(ext, type, point, spec, match, annotation.priority()));
        }
        impls.sort((a, b) -> a.implClass().getName().compareTo(b.implClass().getName()));
        return new Scene(packageCode, scene, List.copyOf(recognition), List.copyOf(impls), loader, active);
    }

    private static MultiValueMap<String, String> parameters() {
        return BmfInvoker.getParameters();
    }

    /** 运行时侧代表各场景包的业务包（加进业务扩展调用器的业务包来源）。 */
    public List<BusinessPlugin> plugins() {
        return plugins;
    }

    /** 已挂载的场景包。 */
    public List<Scene> scenes() {
        return scenes;
    }

    /** 场景包 code（并发上限置 0 用）。 */
    public List<String> packageCodes() {
        return scenes.stream().map(Scene::packageCode).toList();
    }

    public SceneSettings settings() {
        return settings;
    }

    /** bmf 的实现名（实现类名）→ 实现，原指标与日志用；不是场景实现时为 {@code null}。 */
    PlatformDefaultPackage.Entry entryOf(String runnerName) {
        return byRunner.get(runnerName);
    }

    /** 场景实现涉及的扩展点（登记超时用）。 */
    Map<Class<?>, ExtensionPointSpec> points() {
        return points;
    }

    private void bind(Scene scene, Impl impl) {
        List<String> order = settings.orderFor(impl.point());
        int rank = order.isEmpty() ? 0 : order.indexOf(scene.sceneCode());
        if (rank < 0) {
            rank = order.size();
        }
        String sceneCode = scene.sceneCode();
        ExtensionMatch match = impl.match();
        BooleanSupplier active = scene.active();
        Predicate<BizInstance> matcher = target -> target instanceof SpiBizInstance s
                && active.getAsBoolean()
                && settings.enabled(s.biz().identity()).contains(sceneCode)
                && scene.recognizes(s.biz())
                && match.matches(s.biz());
        impl.extension()
                .bind(new SceneExtension.Binding(
                        matcher,
                        ExtensionOrdering.scene(rank, impl.priority(), match),
                        impl.implClass().getName(),
                        ExtensionOrdering.interruptOnError(impl.spec())));
    }

    private void validateCodes() {
        Map<String, String> byScene = new HashMap<>();
        for (Scene s : scenes) {
            String other = byScene.putIfAbsent(s.sceneCode(), s.packageCode());
            if (other != null) {
                throw new IllegalStateException(
                        "scene " + s.sceneCode() + " is provided by two packages: " + other + ", " + s.packageCode());
            }
        }
        Set<String> missing = new TreeSet<>(settings.referencedScenes());
        missing.removeAll(byScene.keySet());
        if (!missing.isEmpty()) {
            throw new IllegalStateException("shop.biz.identities enables scenes without an active scene package: "
                    + missing + " (loaded scenes " + new TreeSet<>(byScene.keySet()) + ")");
        }
    }

    private void validateConflicts() {
        Set<Class<?>> firstMatchPoints = new LinkedHashSet<>();
        for (Scene s : scenes) {
            for (Impl i : s.impls()) {
                if (i.spec().policy() == ExecutionPolicy.FIRST_MATCH) {
                    firstMatchPoints.add(i.point());
                }
            }
        }
        Set<String> errors = new LinkedHashSet<>();
        for (Class<?> point : firstMatchPoints) {
            List<String> order = settings.orderFor(point);
            for (BizIdentity identity : settings.identitiesToCheck()) {
                Set<String> enabled = settings.enabled(identity);
                List<Scene> on = scenes.stream()
                        .filter(s -> s.implementsPoint(point) && enabled.contains(s.sceneCode()))
                        .toList();
                for (int i = 0; i < on.size(); i++) {
                    for (int j = i + 1; j < on.size(); j++) {
                        Scene a = on.get(i);
                        Scene b = on.get(j);
                        if (!order.contains(a.sceneCode()) || !order.contains(b.sceneCode())) {
                            errors.add("scene packages " + a.packageCode() + " (" + a.sceneCode() + ") and "
                                    + b.packageCode() + " (" + b.sceneCode() + ") both implement first-match point "
                                    + point.getSimpleName() + " and are both enabled for " + identity.code()
                                    + "; declare their order in shop.spi.scene-order." + point.getSimpleName());
                        }
                    }
                }
            }
        }
        if (!errors.isEmpty()) {
            throw new IllegalStateException(String.join("; ", errors));
        }
    }

    /** 运行时侧代表一个场景包的 bmf 业务包：挂在根身份上，实现集是场景包里 bmf 创建的实现，类加载器是包的加载器。 */
    static final class MountedScene extends BusinessPlugin {

        private volatile Set<Spi> extensions;

        MountedScene(Scene scene, Set<String> roots, Set<Spi> extensions) {
            this.name = scene.packageCode();
            this.classLoader = scene.loader();
            this.supportedBizCode.addAll(roots);
            this.extensions = Set.copyOf(extensions);
        }

        /** 重新启用后换成新加载的实现与类加载器。 */
        synchronized void replace(Scene scene, Set<Spi> next) {
            this.classLoader = scene.loader();
            this.extensions = Set.copyOf(next);
        }

        @Override
        public void loadAllSpiExtensions() {
            // 实现由场景包自己的 BusinessPlugin（插件管理加载时）创建
        }

        @Override
        protected void doInitialization(EnvEnum env, MultiValueMap<String, String> parameters) {
            // 无额外初始化
        }

        @Override
        public Set<Spi> getAllSpiExtensions() {
            return extensions;
        }
    }
}
