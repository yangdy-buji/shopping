package com.yuanyuan.testplugin.slow;

import com.yuanyuan.bmf.plugin.BusinessPlugin;

/** 测试包的 bmf 业务包声明（插件管理要求每个包至少有一个 BusinessPlugin）。 */
public class SlowPlugin extends BusinessPlugin {

    public SlowPlugin() {
        setName("test-slow");
    }
}
