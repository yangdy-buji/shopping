package com.yuanyuan.agent.application;

import com.yuanyuan.agent.api.AiCompletionApi;

/** 集成测试用：web 角色的测试上下文里没有 worker 的轮询任务，直接推进一轮（批量轮询、素材转存）。 */
public final class AgentTestAccess {

    private AgentTestAccess() {}

    public static int pollDueBatches(AiCompletionApi api) {
        return ((AiModelGateway) api).pollDue(AiBatchPollJob.BATCH_LIMIT);
    }

    /** 推进一轮素材外部图片转存（G1b；web 角色的测试上下文里没有 worker 任务）。 */
    public static int rehostDueAssets(org.springframework.context.ApplicationContext ctx) {
        return ctx.getBean(AssetRehostService.class).runDue(AssetRehostJob.BATCH_LIMIT);
    }

    /** 跑一次经营日报（N3；web 角色的测试上下文里没有 worker 任务）。 */
    public static DailyDigestService.Run runDailyDigest(
            org.springframework.context.ApplicationContext ctx, java.time.LocalDate businessDay) {
        return ctx.getBean(DailyDigestService.class).run(businessDay);
    }

    /** 日报任务的 cron 与时区（N3：核对「洛杉矶每天 07:00」）。 */
    public static String[] dailyDigestSchedule() {
        return new String[] {DailyDigestJob.CRON, DailyDigestJob.ZONE, DailyDigestJob.NAME};
    }
}
