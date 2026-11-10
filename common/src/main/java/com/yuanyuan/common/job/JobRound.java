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
    /** 本轮累计（不随 take 清零），运行结果拦截器在任务结束后读，写进大盘的处理量（变更 iteration-5 #530）。 */
    private static final ThreadLocal<Totals> TOTALS = new ThreadLocal<>();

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

    /** @param processed 本轮处理条数；任务没有上报（既没调 item 也没调 add）时为空，大盘显示“未上报”，不当成 0 */
    public record Reported(Long processed, long failed) {}

    private static final class Totals {
        boolean reported;
        long processed;
        long failed;
    }

    public static void open() {
        CURRENT.set(new Counts());
        TOTALS.set(new Totals());
    }

    public static void close() {
        CURRENT.remove();
        TOTALS.remove();
    }

    public static void item() {
        Counts c = CURRENT.get();
        if (c != null) {
            c.items++;
            Totals t = TOTALS.get();
            t.reported = true;
            t.processed++;
        }
    }

    public static void itemFailed() {
        Counts c = CURRENT.get();
        if (c != null) {
            c.failed++;
            TOTALS.get().failed++;
        }
    }

    /** 批量任务（一条 SQL 处理多行、或服务返回条数）上报本轮处理量，只进大盘，不参与“全部失败”判定。 */
    public static void add(long processed) {
        Totals t = TOTALS.get();
        if (t != null) {
            t.reported = true;
            t.processed += Math.max(processed, 0);
        }
    }

    /** 本轮累计；没有开启本轮时为空结果。 */
    public static Reported reported() {
        Totals t = TOTALS.get();
        if (t == null) {
            return new Reported(null, 0);
        }
        return new Reported(t.reported ? t.processed : null, t.failed);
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
