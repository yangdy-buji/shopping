package com.yuanyuan.spi.runtime.plugin;

import com.yuanyuan.bmf.core.impl.DefaultBusinessPluginSelector;
import com.yuanyuan.bmf.core.spi.BusinessPluginSelector;
import com.yuanyuan.bmf.plugin.BusinessPlugin;
import com.yuanyuan.bmf.plugin.manager.ManagedBusinessPluginSelector;
import com.yuanyuan.bmf.spec.BizInstance;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * 业务扩展的业务包来源：包目录里加载的包（插件管理的快照）加上平台随构建提供的业务包（如 R3 的「平台默认包」）。
 * 不注册成 Spring bean（bmf 的内部扩展点实现了 InitializingBean，Spring 会触发它自带的发现逻辑）。
 */
public final class PackagesAndPlatformSelector implements BusinessPluginSelector {

    private final ManagedBusinessPluginSelector packages;
    private final DefaultBusinessPluginSelector platform;

    public PackagesAndPlatformSelector(SpiPackages spiPackages, List<BusinessPlugin> platformPlugins) {
        this.packages = new ManagedBusinessPluginSelector(spiPackages.manager());
        this.platform = new DefaultBusinessPluginSelector(platformPlugins);
    }

    @Override
    public BusinessPlugin select(BizInstance bizInstance, String extensionCode) {
        BusinessPlugin selected = packages.select(bizInstance, extensionCode);
        return selected != null ? selected : platform.select(bizInstance, extensionCode);
    }

    @Override
    public List<BusinessPlugin> all() {
        List<BusinessPlugin> all = new ArrayList<>(packages.all());
        all.addAll(platform.all());
        return Collections.unmodifiableList(all);
    }

    @Override
    public Object pluginsVersion() {
        return List.of(packages.pluginsVersion(), platform.pluginsVersion());
    }

    @Override
    public void initialize() {
        // 两个来源都已就绪：包由 SpiPackages 加载，平台业务包由配置初始化
    }
}
