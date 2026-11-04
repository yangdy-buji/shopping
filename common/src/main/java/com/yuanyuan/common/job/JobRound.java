package com.yuanyuan.common.job;

/**
 * 本轮定时任务的逐条处理计数（验收修复 B，变更 iteration-5 #327）：扫表任务逐条容错，单条失败只记日志不中断本批（一条毒丸不能饿死后面的），
 * 但数据库或渠道整体故障时每条都失败，心跳不能因此仍是绿的。
 *
 * <p>循环内每条调用 {@link #item()}，catch 里调用 {@link #itemFailed()}；任务边界由 worker 的运行结果拦截器（{@code @SchedulerLock} 方法）开关，
 * 汇总由 {@link JobHeartbeat#success(String)} 处理：有失败项累加 {@code job_items_failed_total{job}}；有候选且全部失败时不上报成功并抛
 * {@link JobItemsFailedException}，所以心跳告警、job_status 与手动执行记录同时变红。部分失败仍算成功：一条坏数据不应该让任务永久变红，由失败项告警提醒。
 *
 * <p>只统计同一线程内的调用（任务都在调度线程内逐条处理）。没有开启本轮（web 角色、单元测试直接调服务）时全部空操作。
 */
public final class JobRound {

    private static final ThreadLocal<Counts> CURRENT = new ThreadLocal<>();

    private JobRound() {}

    /** 本轮计数。 */
    public static final class Counts {
        private int items;
        private int failed;

        public int items() {
            return items;
        }

        public int failed() {
            return failed;
        }

        /** 有候选且全部失败（catch 里漏调 item 时也算）。 */
        public boolean allFailed() {
            return failed > 0 && failed >= items;
        }
    }

    public static void open() {
        CURRENT.set(new Counts());
    }

    public static void close() {
        CURRENT.remove();
    }

    public static void item() {
        Counts c = CURRENT.get();
        if (c != null) {
            c.items++;
        }
    }

    public static void itemFailed() {
        Counts c = CURRENT.get();
        if (c != null) {
            c.failed++;
        }
    }

    /** 取走当前计数并清零（同一轮多次上报心跳不重复累加）；没有开启本轮时返回空。 */
    static Counts take() {
        Counts c = CURRENT.get();
        if (c != null) {
            CURRENT.set(new Counts());
        }
        return c;
    }
}
