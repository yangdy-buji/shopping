package com.yuanyuan.testplugin.broken;

import com.yuanyuan.bmf.plugin.BusinessPlugin;
import com.yuanyuan.bmf.plugin.EnvEnum;
import org.springframework.util.MultiValueMap;

/** 测试包的 bmf 业务包声明（插件管理要求每个包至少有一个 BusinessPlugin）。 */
public class BrokenPlugin extends BusinessPlugin {

    public BrokenPlugin() {
        setName("test-broken");
    }

    @Override
    protected void doInitialization(EnvEnum env, MultiValueMap<String, String> parameters) {
        throw new IllegalStateException("broken plugin cannot initialize");
    }
}
