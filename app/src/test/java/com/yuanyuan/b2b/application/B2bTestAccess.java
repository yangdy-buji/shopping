package com.yuanyuan.b2b.application;

import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.Collection;
import org.springframework.context.ApplicationContext;

/** 集成测试用：web 角色的测试上下文里没有 worker 的任务，直接推进一轮。 */
public final class B2bTestAccess {

    private B2bTestAccess() {}

    /** 推进一轮发布；返回这一轮有没有处理发布。 */
    public static boolean publishOnce(ApplicationContext ctx) {
        return ctx.getBean(SitePublisher.class).runOnce(() -> {});
    }

    public static void liveCheckOnce(ApplicationContext ctx) {
        ctx.getBean(SiteLiveChecker.class).runOnce();
    }

    /** 告警限频与漂移核对的进程内状态清零（测试之间不互相影响）。 */
    public static void resetWatch(ApplicationContext ctx) {
        ctx.getBean(SitePublisher.class).unavailableAlertedAt = null;
        ctx.getBean(SiteLiveChecker.class).driftCheckedAt = null;
        ctx.getBean(SiteLiveChecker.class).driftAlerted = false;
    }

    public static void unavailableAlertedAgo(ApplicationContext ctx, int minutes) {
        ctx.getBean(SitePublisher.class).unavailableAlertedAt =
                LocalDateTime.now(ZoneOffset.UTC).minusMinutes(minutes);
    }

    public static void driftCheckDue(ApplicationContext ctx) {
        ctx.getBean(SiteLiveChecker.class).driftCheckedAt = null;
    }

    public static void forgetMedia(ApplicationContext ctx, Collection<String> objectKeys) {
        SiteMediaCache cache = ctx.getBean(SiteMediaCache.class);
        objectKeys.forEach(cache::forget);
    }

    /** 按库里当前内容组装快照（图片 key 原样），返回站点会拒绝的语义问题（{@code SnapshotRules}）。 */
    public static java.util.List<String> snapshotProblems(ApplicationContext ctx) {
        SnapshotSource source = ctx.getBean(SnapshotReader.class).read();
        return com.yuanyuan.b2b.domain.SnapshotRules.problems(
                SnapshotBuilder.build(source, k -> k, java.time.Instant.now()).model());
    }

    /** 快照内容（按契约校验通过才返回规范化哈希）。 */
    public static String validHash(String snapshotJson) {
        SnapshotValidator.requireValid(snapshotJson);
        return SnapshotJson.contentSha256(SnapshotJson.parse(snapshotJson));
    }
}
