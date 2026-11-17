package com.yuanyuan.testplugin.beta;

import com.yuanyuan.bmf.plugin.BusinessPlugin;

/** 测试包的 bmf 业务包声明（插件管理要求每个包至少有一个 BusinessPlugin）。 */
public class BetaPlugin extends BusinessPlugin {

    public BetaPlugin() {
        setName("test-beta");
    }
}
