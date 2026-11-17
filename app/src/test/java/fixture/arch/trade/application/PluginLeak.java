package fixture.arch.trade.application;

import fixture.arch.plugin.demo.DemoProvider;

/** 夹具（违规）：平台模块直接引用包里的类，应当经 SpiInvoker 与契约调用。 */
public class PluginLeak {

    public String quote() {
        return new DemoProvider().quote();
    }
}
