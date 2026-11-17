package com.yuanyuan.testplugin.alpha;

import com.yuanyuan.bmf.plugin.BusinessPlugin;

/** 测试包的 bmf 业务包声明（插件管理要求每个包至少有一个 BusinessPlugin）。 */
public class AlphaPlugin extends BusinessPlugin {

    public AlphaPlugin() {
        // vsmall.2c 的业务扩展：GreetingExt 由独立的子容器注册（bmf 原生方式）
        withBusinessExtension("vsmall.2c", 10, AlphaGreeting.class);
        setName("test-alpha");
    }
}
