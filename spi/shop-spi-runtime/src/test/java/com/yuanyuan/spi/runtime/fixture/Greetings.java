package com.yuanyuan.spi.runtime.fixture;

import com.yuanyuan.bmf.plugin.BusinessPlugin;
import com.yuanyuan.bmf.spec.BizExt;
import com.yuanyuan.bmf.spec.Scenario;

/** 单测用的平台业务包与扩展实现。 */
public final class Greetings {

    private Greetings() {}

    /** vsmall.2c 的业务包。 */
    public static BusinessPlugin vsmall() {
        BusinessPlugin plugin = new BusinessPlugin() {};
        plugin.withBusinessExtension("vsmall.2c", 10, VsmallGreeting.class, GiftGreeting.class);
        plugin.setName("biz-vsmall");
        return plugin;
    }

    /** 未声明身份的平台默认包：须覆盖 isSupport 为真（bmf 缺省按声明的身份匹配，空集合永远不匹配；同 AllInOneBusinessPlugin）。 */
    public static BusinessPlugin platformDefault() {
        BusinessPlugin plugin = new BusinessPlugin() {
            @Override
            public boolean isSupport(com.yuanyuan.bmf.spec.BizInstance bizInstance) {
                return true;
            }
        };
        plugin.withSolution("platform-default", 100, DefaultGreeting.class);
        plugin.setName("platform-default");
        return plugin;
    }

    public static class VsmallGreeting extends BizExt implements GreetExt {
        @Override
        public String greet(String name) {
            if ("boom".equals(name)) {
                throw new IllegalArgumentException("bad name");
            }
            if ("slow".equals(name)) {
                try {
                    Thread.sleep(2_000);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }
            return "vsmall:" + name;
        }
    }

    @Scenario("gift")
    public static class GiftGreeting extends BizExt implements GreetExt {
        @Override
        public String greet(String name) {
            return "gift:" + name;
        }
    }

    public static class DefaultGreeting extends BizExt implements GreetExt {
        @Override
        public String greet(String name) {
            return "default:" + name;
        }
    }
}
