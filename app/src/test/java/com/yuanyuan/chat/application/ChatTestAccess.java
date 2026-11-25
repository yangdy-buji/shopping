package com.yuanyuan.chat.application;

import com.yuanyuan.chat.domain.ChatAiAvailability;
import org.springframework.context.ApplicationContext;

/** 集成测试用：推进 worker 任务的一轮、看与清聊天 AI 的熔断。 */
public final class ChatTestAccess {

    private ChatTestAccess() {}

    public static void route(ApplicationContext ctx) {
        ctx.getBean(ChatRoute.class).runOnce();
    }

    public static void summaries(ApplicationContext ctx) {
        ctx.getBean(ChatSummarizer.class).runOnce();
    }

    public static void closeBreaker(ApplicationContext ctx) {
        for (ChatAiBreaker.Use u : ChatAiBreaker.Use.values()) {
            ctx.getBean(ChatAiBreaker.class).success(u);
        }
    }

    public static boolean aiAvailable(ApplicationContext ctx) {
        return ctx.getBean(ChatAiAvailability.class).available();
    }
}
