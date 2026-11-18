package com.yuanyuan.spi.runtime;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * 运行时参数（{@code shop.spi.*}，平台 SPI 计划 R1）。业务身份到实现与参数的绑定不在这里，在 {@code shop.biz.*}（SPI 规范页「配置」）。
 */
@ConfigurationProperties("shop.spi")
public class SpiRuntimeProperties {

    /** 内置共享白名单之外、平台与包共享的类与包（SPI 规范页「第一层：类加载隔离」，platform-spi #3）：契约与契约用到的值对象，按类精确列出。 */
    public static final List<String> SHARED_PACKAGES = List.of(
            "com.yuanyuan.spi",
            "com.yuanyuan.common.Money",
            "com.yuanyuan.common.Quantity",
            "com.yuanyuan.common.model");

    /** 包目录（环境变量 {@code SHOP_PLUGINS_DIR}）：启动时加载其下每个包目录或 zip；不存在时没有包。 */
    private String pluginsDir = "/app/plugins";

    /** 安装工作目录（插件管理把包复制到 {@code <工作目录>/<code>/<版本>} 后加载）；空表示每次启动新建临时目录。 */
    private String workDir = "";

    /** 提供方操作的缺省超时（毫秒）；契约方法上 {@code @SpiOperation(timeoutMs)} 与 {@link #timeoutMs} 可以覆盖。 */
    private long providerTimeoutMs = 30_000;

    /** 业务扩展点的缺省超时（毫秒，SPI 规范页「业务扩展点的统一外形」缺省 100）。 */
    private long extensionTimeoutMs = 100;

    /** 按操作覆盖超时：键 {@code <接口全名>#<方法名>}（配置里写成 {@code "[com.x.FooProvider#bar]": 500}）。不允许 0（0 会关掉超时与类加载器切换）。 */
    private Map<String, Long> timeoutMs = new LinkedHashMap<>();

    /** 每个包（提供方按「包 + 连接」）同时在途的调用上限，满了立即拒绝（请求未发出）。 */
    private int maxConcurrentPerPlugin = 64;

    /** 追加的共享包或类（{@link #SHARED_PACKAGES} 之外，需要时由新契约补）。 */
    private List<String> sharedPackages = new ArrayList<>();

    /** bmf 选择结果缓存（前提：扩展实现只按业务身份与场景匹配）。R3 起业务扩展的调用器固定关闭（平台实现按属性匹配），见 {@code SpiRuntimeConfiguration#extensionInvokerParameters}。 */
    private boolean selectionCache = true;

    /** 包启停状态与 sys_config（{@code spi.packages.disabled}）对齐的间隔（平台 SPI 计划 R6，变更 platform-spi #272）。 */
    private java.time.Duration stateSyncInterval = java.time.Duration.ofSeconds(15);

    public java.time.Duration getStateSyncInterval() {
        return stateSyncInterval;
    }

    public void setStateSyncInterval(java.time.Duration stateSyncInterval) {
        this.stateSyncInterval = stateSyncInterval;
    }

    /**
     * 场景包的先后（平台 SPI 计划 R4）：扩展点接口简名（或全名）→ 场景编码列表，靠前的先执行。两个场景包在同一个「取第一个」扩展点上都有实现、
     * 且在同一业务身份上都启用时必须在这里声明，否则启动失败。
     */
    private Map<String, List<String>> sceneOrder = new LinkedHashMap<>();

    public String getPluginsDir() {
        return pluginsDir;
    }

    public void setPluginsDir(String pluginsDir) {
        this.pluginsDir = pluginsDir;
    }

    public String getWorkDir() {
        return workDir;
    }

    public void setWorkDir(String workDir) {
        this.workDir = workDir;
    }

    public long getProviderTimeoutMs() {
        return providerTimeoutMs;
    }

    public void setProviderTimeoutMs(long providerTimeoutMs) {
        this.providerTimeoutMs = providerTimeoutMs;
    }

    public long getExtensionTimeoutMs() {
        return extensionTimeoutMs;
    }

    public void setExtensionTimeoutMs(long extensionTimeoutMs) {
        this.extensionTimeoutMs = extensionTimeoutMs;
    }

    public Map<String, Long> getTimeoutMs() {
        return timeoutMs;
    }

    public void setTimeoutMs(Map<String, Long> timeoutMs) {
        this.timeoutMs = timeoutMs == null ? new LinkedHashMap<>() : new LinkedHashMap<>(timeoutMs);
    }

    public int getMaxConcurrentPerPlugin() {
        return maxConcurrentPerPlugin;
    }

    public void setMaxConcurrentPerPlugin(int maxConcurrentPerPlugin) {
        this.maxConcurrentPerPlugin = maxConcurrentPerPlugin;
    }

    public List<String> getSharedPackages() {
        return sharedPackages;
    }

    public void setSharedPackages(List<String> sharedPackages) {
        this.sharedPackages = sharedPackages == null ? new ArrayList<>() : new ArrayList<>(sharedPackages);
    }

    public boolean isSelectionCache() {
        return selectionCache;
    }

    public void setSelectionCache(boolean selectionCache) {
        this.selectionCache = selectionCache;
    }

    public Map<String, List<String>> getSceneOrder() {
        return sceneOrder;
    }

    public void setSceneOrder(Map<String, List<String>> sceneOrder) {
        this.sceneOrder = sceneOrder == null ? new LinkedHashMap<>() : new LinkedHashMap<>(sceneOrder);
    }

    /** 共享白名单：{@link #SHARED_PACKAGES} 加上 {@link #sharedPackages}。 */
    public List<String> effectiveSharedPackages() {
        List<String> all = new ArrayList<>(SHARED_PACKAGES);
        sharedPackages.stream()
                .filter(s -> s != null && !s.isBlank())
                .map(String::trim)
                .forEach(all::add);
        return List.copyOf(all);
    }
}
