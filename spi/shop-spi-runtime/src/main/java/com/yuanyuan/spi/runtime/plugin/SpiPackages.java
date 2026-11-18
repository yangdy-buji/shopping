package com.yuanyuan.spi.runtime.plugin;

import com.yuanyuan.bmf.plugin.BusinessPlugin;
import com.yuanyuan.bmf.plugin.manager.DefaultPluginManager;
import com.yuanyuan.bmf.plugin.manager.LoadedPlugin;
import com.yuanyuan.bmf.plugin.manager.PluginCode;
import com.yuanyuan.bmf.plugin.manager.PluginCoordinate;
import com.yuanyuan.bmf.plugin.manager.PluginManagerProperties;
import com.yuanyuan.bmf.plugin.manager.PluginOperationResult;
import com.yuanyuan.bmf.plugin.manager.PluginSnapshot;
import com.yuanyuan.spi.CapabilityProvider;
import com.yuanyuan.spi.runtime.ext.ScenePackages;
import com.yuanyuan.spi.scene.ScenePlugin;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.ServiceLoader;
import java.util.stream.Stream;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * 包目录加载与包状态（SPI 规范页「生命周期」，平台 SPI 计划 R1 步骤 3）。
 *
 * <p>启动时扫描 {@code SHOP_PLUGINS_DIR} 下每个包目录与 zip（不递归、跳过点开头的项），经 bmf 插件管理逐个安装并启用；
 * 插件管理把包复制到工作目录 {@code <work>/<code>/<版本>} 后再加载，所以包目录可以只读。每个包：
 * <ol>
 *   <li>自己优先的类加载器（共享白名单见 {@code SpiRuntimeProperties#SHARED_PACKAGES}）；
 *   <li>ServiceLoader 找出包里的 {@link CapabilityProvider}（只认包自己加载的类），读 {@code descriptor().code()}；
 *   <li>校验契约版本范围（清单 {@code plugin.spiRequires}）与同一契约下提供方 code 唯一。
 * </ol>
 * 任何一步失败（含构造器、静态初始化抛出的 {@link Error}）只把这个包标为 FAILED；清单标了 {@code plugin.critical=true} 的包失败时
 * {@link #load} 整体抛错，应用起不来（SPI 规范页「第二层：故障隔离 → 加载失败不连坐」）。bmf 插件管理的 HTTP 端口不开。
 */
public final class SpiPackages implements AutoCloseable {

    private static final Logger log = LoggerFactory.getLogger(SpiPackages.class);

    private final DefaultPluginManager manager;
    private final Clock clock;
    private final Map<String, PackageStatus> statuses = Collections.synchronizedMap(new LinkedHashMap<>());
    private final Map<String, ScenePackages.Scene> scenes = Collections.synchronizedMap(new LinkedHashMap<>());
    private final List<java.util.function.Consumer<ScenePackages.Scene>> sceneListeners =
            new java.util.concurrent.CopyOnWriteArrayList<>();

    /** 场景包重新启用（R6）后读出新实现时通知（运行时用它换进已挂载的场景，{@link ScenePackages#remount}）。 */
    public void onSceneReloaded(java.util.function.Consumer<ScenePackages.Scene> listener) {
        sceneListeners.add(listener);
    }

    /** 场景包的 {@code plugin.type}。 */
    public static final String SCENE_TYPE = "scene";
    /** 每个已加载包里的提供方（按加载实例缓存，包被停用或换版本后自然不再出现在快照里）。 */
    private final Map<LoadedPlugin, List<ProviderEntry>> discovered =
            Collections.synchronizedMap(new IdentityHashMap<>());
    /** 加载成功的包的清单（重新启用时再校验契约版本范围用）。 */
    private final Map<String, PackageManifest> manifests = Collections.synchronizedMap(new LinkedHashMap<>());

    private volatile Catalog catalog = Catalog.EMPTY;
    private final Path workDir;
    private volatile boolean deleteWorkDirOnClose;

    public SpiPackages(Path workDir, List<String> sharedPackages, Clock clock) {
        this.manager = new DefaultPluginManager(
                new PluginManagerProperties(true, false, "127.0.0.1", 0, workDir, "", true, sharedPackages));
        this.clock = clock;
        this.workDir = workDir;
    }

    /** 关闭时删除工作目录（工作目录是本次启动新建的临时目录时）。 */
    public SpiPackages deleteWorkDirOnClose() {
        this.deleteWorkDirOnClose = true;
        return this;
    }

    @Override
    public void close() {
        manager.close();
        if (deleteWorkDirOnClose && Files.isDirectory(workDir)) {
            try (Stream<Path> walk = Files.walk(workDir)) {
                walk.sorted(java.util.Comparator.reverseOrder())
                        .forEach(p -> p.toFile().delete());
            } catch (IOException e) {
                log.debug("cannot delete SPI work directory {}", workDir, e);
            }
        }
    }

    /** 加载目录下全部包；关键包失败时抛 {@link IllegalStateException}。目录不存在时没有包。 */
    public SpiPackages load(Path pluginsDir) {
        List<Path> sources = sources(pluginsDir);
        List<String> criticalFailures = new ArrayList<>();
        Thread thread = Thread.currentThread();
        ClassLoader previous = thread.getContextClassLoader();
        // 插件管理以线程上下文类加载器作为包加载器的父加载器：固定为平台自己的加载器
        thread.setContextClassLoader(SpiPackages.class.getClassLoader());
        try {
            for (Path source : sources) {
                PackageStatus status = loadOne(source);
                statuses.put(status.code(), status);
                if (status.state() == PackageStatus.State.FAILED) {
                    log.warn(
                            "SPI package {} ({}) failed to load: {}",
                            status.code(),
                            source.getFileName(),
                            status.error());
                    if (status.critical()) {
                        criticalFailures.add(status.code() + ": " + status.error());
                    }
                } else {
                    log.info(
                            "SPI package {} {} active, providers {}",
                            status.code(),
                            status.version(),
                            status.providers());
                }
            }
        } finally {
            thread.setContextClassLoader(previous);
        }
        if (!criticalFailures.isEmpty()) {
            throw new IllegalStateException(
                    "critical SPI package failed to load: " + String.join("; ", criticalFailures));
        }
        return this;
    }

    private PackageStatus loadOne(Path source) {
        String sourceName = source.getFileName().toString();
        PackageManifest manifest;
        try {
            manifest = PackageManifest.read(source);
        } catch (RuntimeException e) {
            return failed(sourceName, null, sourceName, PackageManifest.empty(), message(e));
        }
        if (manifest.code() != null && statuses.containsKey(manifest.code())) {
            return failed(
                    manifest.code() + "@" + sourceName,
                    null,
                    sourceName,
                    manifest,
                    "duplicate package code " + manifest.code() + " (already loaded from "
                            + statuses.get(manifest.code()).source() + ")");
        }
        PluginOperationResult result;
        try {
            result = manager.install(source, true);
        } catch (Throwable e) { // 构造器、静态初始化的 Error（ServiceConfigurationError、LinkageError）不在插件管理的捕获范围
            return failed(
                    manifest.code() == null ? sourceName : manifest.code(), null, sourceName, manifest, message(e));
        }
        if (!result.success()) {
            String code = result.plugin() != null
                    ? result.plugin().code()
                    : manifest.code() != null ? manifest.code() : sourceName;
            String version = result.plugin() == null ? null : result.plugin().version();
            return failed(code, version, sourceName, manifest, result.message());
        }
        String code = result.plugin().code();
        String version = result.plugin().version();
        LoadedPlugin loaded =
                manager.snapshot().activePlugin(new PluginCode(code)).orElse(null);
        if (loaded == null) {
            return failed(code, version, sourceName, manifest, "package is not active after enable");
        }
        try {
            List<ProviderEntry> providers = discover(loaded, manifest);
            readScene(loaded, manifest, code);
            discovered.put(loaded, providers);
            manifests.put(code, manifest);
            refreshCatalog();
            return new PackageStatus(
                    code,
                    version,
                    sourceName,
                    manifest.type(),
                    manifest.critical(),
                    PackageStatus.State.ACTIVE,
                    providers.stream()
                            .map(p -> p.instance().getClass().getSimpleName() + ":" + p.code())
                            .toList(),
                    null,
                    clock.instant());
        } catch (Throwable e) {
            manager.disable(new PluginCode(code));
            discovered.remove(loaded);
            scenes.remove(code);
            refreshCatalog();
            return failed(code, version, sourceName, manifest, message(e));
        }
    }

    private List<ProviderEntry> discover(LoadedPlugin loaded, PackageManifest manifest) {
        ClassLoader loader = loaded.classLoader();
        Thread thread = Thread.currentThread();
        ClassLoader previous = thread.getContextClassLoader();
        thread.setContextClassLoader(loader);
        try {
            List<ProviderEntry> out = new ArrayList<>();
            for (CapabilityProvider provider : ServiceLoader.load(CapabilityProvider.class, loader)) {
                if (provider.getClass().getClassLoader() != loader) {
                    continue; // 平台 classpath 上的登记（自己优先的资源查找也会带上父加载器的）不属于这个包
                }
                String code = provider.descriptor().code();
                for (Class<?> contract : ContractVersions.contractsOf(provider.getClass())) {
                    ContractVersions.check(manifest.spiRequires(), contract).ifPresent(reason -> {
                        throw new IllegalStateException("contract version mismatch: " + reason);
                    });
                    Optional<ProviderEntry> clash = catalog.find(contract, code);
                    if (clash.isPresent()) {
                        throw new IllegalStateException("provider " + code + " of " + contract.getSimpleName()
                                + " is already provided by package "
                                + clash.get().packageCode());
                    }
                }
                out.add(new ProviderEntry(
                        code,
                        provider,
                        loaded.coordinate().code(),
                        loaded.coordinate().version(),
                        loader));
            }
            return List.copyOf(out);
        } finally {
            thread.setContextClassLoader(previous);
        }
    }

    /**
     * 场景包（{@code plugin.type=scene}，平台 SPI 计划 R4）：读出场景声明并做结构校验，不合格时抛出（该包标为 FAILED）。其他类型的包不能带
     * {@link ScenePlugin}。
     */
    private void readScene(LoadedPlugin loaded, PackageManifest manifest, String code) {
        boolean declaresScene = loaded.plugins().stream().anyMatch(ScenePlugin.class::isInstance);
        if (!SCENE_TYPE.equals(manifest.type())) {
            if (declaresScene) {
                throw new IllegalStateException("package " + code + " declares a ScenePlugin but plugin.type is "
                        + manifest.type() + " (scene packages use plugin.type=scene)");
            }
            return;
        }
        scenes.put(code, ScenePackages.read(code, loaded.plugins(), loaded.classLoader(), () -> isActive(code)));
    }

    private boolean isActive(String code) {
        PackageStatus s = statuses.get(code);
        return s != null && s.state() == PackageStatus.State.ACTIVE;
    }

    /** 加载成功的场景包（按加载顺序；之后被停用的仍在，调用时按包状态判定）。 */
    public List<ScenePackages.Scene> scenes() {
        synchronized (scenes) {
            return List.copyOf(scenes.values());
        }
    }

    private PackageStatus failed(String code, String version, String source, PackageManifest manifest, String error) {
        return new PackageStatus(
                code,
                version,
                source,
                manifest.type(),
                manifest.critical(),
                PackageStatus.State.FAILED,
                List.of(),
                error,
                clock.instant());
    }

    private static List<Path> sources(Path dir) {
        if (dir == null || !Files.isDirectory(dir)) {
            log.info("SPI plugins directory {} does not exist, no packages loaded", dir);
            return List.of();
        }
        try (Stream<Path> children = Files.list(dir)) {
            return children.filter(p -> !p.getFileName().toString().startsWith("."))
                    .filter(p ->
                            Files.isDirectory(p) || p.getFileName().toString().endsWith(".zip"))
                    .sorted()
                    .toList();
        } catch (IOException e) {
            throw new UncheckedIOException("cannot list SPI plugins directory " + dir, e);
        }
    }

    private static String message(Throwable e) {
        Throwable root = e;
        while (root.getCause() != null && root.getCause() != root) {
            root = root.getCause();
        }
        String text = root.getMessage() == null
                ? root.getClass().getName()
                : root.getClass().getSimpleName() + ": " + root.getMessage();
        return text.length() > 500 ? text.substring(0, 500) : text;
    }

    private synchronized void refreshCatalog() {
        PluginSnapshot snapshot = manager.snapshot();
        List<ProviderEntry> all = new ArrayList<>();
        for (LoadedPlugin plugin : snapshot.activePlugins()) {
            all.addAll(discovered.getOrDefault(plugin, List.of()));
        }
        catalog = new Catalog(snapshot, all);
    }

    /** 当前可用的提供方（包被停用后不再出现）。 */
    public Catalog catalog() {
        Catalog current = catalog;
        if (current.snapshot != manager.snapshot()) {
            refreshCatalog();
            current = catalog;
        }
        return current;
    }

    public List<PackageStatus> statuses() {
        synchronized (statuses) {
            return List.copyOf(statuses.values());
        }
    }

    public Optional<PackageStatus> status(String code) {
        return Optional.ofNullable(statuses.get(code));
    }

    /**
     * 停用一个包（R6 的启停入口用）：之后的调用不再选中它的提供方与扩展实现（提供方沿身份链取父身份的绑定，业务扩展沿身份链落到父身份或平台默认包）。
     * 只对 ACTIVE 的包生效；FAILED 的包本来就不可用，保持 FAILED。
     */
    public synchronized boolean disable(String code) {
        PackageStatus status = statuses.get(code);
        if (status == null || status.state() == PackageStatus.State.FAILED) {
            return false;
        }
        if (status.state() == PackageStatus.State.DISABLED) {
            return true;
        }
        PluginOperationResult r = manager.disable(new PluginCode(code));
        statuses.put(code, status.withState(PackageStatus.State.DISABLED, null, clock.instant()));
        refreshCatalog();
        log.info("SPI package {} {} disabled", code, status.version());
        return r.success();
    }

    /**
     * 重新启用一个被停用的包（R6，变更 platform-spi #272）：插件管理用工作目录里已安装的同一版本新建类加载器并启用，再重新发现提供方
     * （含契约版本范围与 code 唯一校验）。只对 DISABLED 的包生效；FAILED 的包要修好后随镜像重新发布。
     *
     * @return 启用成功（或本来就是 ACTIVE）为 {@code true}；包不存在、不是 DISABLED、或重新加载失败为 {@code false}（失败时仍为
     *     DISABLED，原因写在 {@link PackageStatus#error()}）
     */
    public synchronized boolean enable(String code) {
        PackageStatus status = statuses.get(code);
        if (status == null || status.state() == PackageStatus.State.FAILED || status.version() == null) {
            return false;
        }
        if (status.state() == PackageStatus.State.ACTIVE) {
            return true;
        }
        PackageManifest manifest = manifests.getOrDefault(code, PackageManifest.empty());
        Thread thread = Thread.currentThread();
        ClassLoader previous = thread.getContextClassLoader();
        // 与 load 相同：包加载器的父加载器固定为平台自己的加载器
        thread.setContextClassLoader(SpiPackages.class.getClassLoader());
        try {
            PluginOperationResult result;
            try {
                result = manager.enable(new PluginCoordinate(code, status.version()));
            } catch (Throwable e) {
                return stillDisabled(code, status, message(e));
            }
            if (!result.success()) {
                return stillDisabled(code, status, result.message());
            }
            LoadedPlugin loaded =
                    manager.snapshot().activePlugin(new PluginCode(code)).orElse(null);
            if (loaded == null) {
                return stillDisabled(code, status, "package is not active after enable");
            }
            try {
                discovered.put(loaded, discover(loaded, manifest));
                // 场景包（R4）：重新加载出的是新实例与新类加载器，换进已挂载的场景
                readScene(loaded, manifest, code);
                ScenePackages.Scene scene = scenes.get(code);
                if (scene != null) {
                    sceneListeners.forEach(l -> l.accept(scene));
                }
            } catch (Throwable e) {
                manager.disable(new PluginCode(code));
                discovered.remove(loaded);
                refreshCatalog();
                return stillDisabled(code, status, message(e));
            }
            refreshCatalog();
            statuses.put(code, status.withState(PackageStatus.State.ACTIVE, null, clock.instant()));
            log.info("SPI package {} {} re-enabled", code, status.version());
            return true;
        } finally {
            thread.setContextClassLoader(previous);
        }
    }

    private boolean stillDisabled(String code, PackageStatus status, String error) {
        statuses.put(code, status.withState(PackageStatus.State.DISABLED, error, clock.instant()));
        log.warn("SPI package {} {} could not be re-enabled: {}", code, status.version(), error);
        return false;
    }

    /** 插件管理（bmf 调用器的业务包选择器用）。 */
    public DefaultPluginManager manager() {
        return manager;
    }

    /** 业务包实例 → 所在包 code（指标的 plugin 标签用）。 */
    public Optional<String> packageOf(BusinessPlugin plugin) {
        for (LoadedPlugin loaded : manager.snapshot().activePlugins()) {
            if (loaded.plugins().contains(plugin)) {
                return Optional.of(loaded.coordinate().code());
            }
        }
        return Optional.empty();
    }

    /** 提供方目录：契约 → code → 实例。 */
    public static final class Catalog {
        static final Catalog EMPTY = new Catalog(null, List.of());

        private final PluginSnapshot snapshot;
        private final List<ProviderEntry> entries;

        Catalog(PluginSnapshot snapshot, List<ProviderEntry> entries) {
            this.snapshot = snapshot;
            this.entries = List.copyOf(entries);
        }

        /** 实现了某契约的提供方，按 code。 */
        public Map<String, ProviderEntry> of(Class<?> contract) {
            Map<String, ProviderEntry> out = new LinkedHashMap<>();
            for (ProviderEntry e : entries) {
                if (contract.isInstance(e.instance())) {
                    out.putIfAbsent(e.code(), e);
                }
            }
            return out;
        }

        public Optional<ProviderEntry> find(Class<?> contract, String code) {
            return Optional.ofNullable(of(contract).get(code));
        }

        public List<ProviderEntry> all() {
            return entries;
        }
    }
}
