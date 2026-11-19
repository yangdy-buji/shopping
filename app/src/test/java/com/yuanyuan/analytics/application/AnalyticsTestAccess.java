package com.yuanyuan.analytics.application;

import org.springframework.context.ApplicationContext;

/** 集成测试用：web 角色的测试上下文里没有 worker 的转发任务，直接推进一轮发件箱转发（平台 SPI K2）。 */
public final class AnalyticsTestAccess {

    private AnalyticsTestAccess() {}

    public static int forwardOnce(ApplicationContext ctx) {
        return ctx.getBean(ServerEventForwarder.class).forwardOnce();
    }
}
