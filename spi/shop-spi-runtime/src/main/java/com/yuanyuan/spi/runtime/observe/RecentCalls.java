package com.yuanyuan.spi.runtime.observe;

import java.time.Clock;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 本实例近一小时的 SPI 调用量与失败数（管理后台「扩展与接入」包列表用，平台 SPI 计划 R6，变更 platform-spi #273）。
 *
 * <p>{@code shop.spi.calls} 是启动以来的累计计数，算不出「近一小时」，所以这里按包另记一份 60 个一分钟桶的滚动窗口（只在进程内，
 * 每个 web / worker 实例各自一份；跨实例的全量看 Prometheus 的 {@code shop.spi.calls}）。
 *
 * <p>失败的口径：结果不是 {@code success} 也不是 {@code business_rejected}（业务拒绝是对方正常给出的业务结论，如卡被拒，不算包出了问题）。
 * 同时记下每个包最近一次失败（时间、契约或扩展点、结果分类），作为页面上的「最近错误」。
 */
public final class RecentCalls {

    static final int MINUTES = 60;

    private final Clock clock;
    private final Map<String, Window> windows = new ConcurrentHashMap<>();

    public RecentCalls(Clock clock) {
        this.clock = clock;
    }

    /** 一个包近一小时的统计；{@code lastFailure} 没有为 {@code null}。 */
    public record Stats(long calls, long failures, LastFailure lastFailure) {
        public static final Stats EMPTY = new Stats(0, 0, null);

        /** 失败率（0–1），没有调用为 0。 */
        public double failureRate() {
            return calls == 0 ? 0 : (double) failures / calls;
        }
    }

    /** @param spi 契约或扩展点接口简名 @param outcome 结果分类（同指标 outcome 标签） */
    public record LastFailure(Instant at, String spi, String outcome) {}

    static boolean failed(String outcome) {
        return !"success".equals(outcome) && !"business_rejected".equals(outcome);
    }

    public void record(String plugin, String spi, String outcome) {
        Instant now = clock.instant();
        Window w = windows.computeIfAbsent(plugin, k -> new Window());
        w.add(now.getEpochSecond() / 60, failed(outcome), failed(outcome) ? new LastFailure(now, spi, outcome) : null);
    }

    /** 按包 code 的统计（只含近一小时有调用或有失败记录的包）。 */
    public Map<String, Stats> snapshot() {
        long minute = clock.instant().getEpochSecond() / 60;
        Map<String, Stats> out = new LinkedHashMap<>();
        windows.forEach((plugin, w) -> out.put(plugin, w.stats(minute)));
        return out;
    }

    public Stats of(String plugin) {
        Window w = windows.get(plugin);
        return w == null ? Stats.EMPTY : w.stats(clock.instant().getEpochSecond() / 60);
    }

    private static final class Window {
        private final long[] minutes = new long[MINUTES];
        private final long[] calls = new long[MINUTES];
        private final long[] failures = new long[MINUTES];
        private LastFailure last;

        synchronized void add(long minute, boolean failed, LastFailure failure) {
            int i = (int) Math.floorMod(minute, (long) MINUTES);
            if (minutes[i] != minute) {
                minutes[i] = minute;
                calls[i] = 0;
                failures[i] = 0;
            }
            calls[i]++;
            if (failed) {
                failures[i]++;
                last = failure;
            }
        }

        synchronized Stats stats(long minute) {
            long c = 0;
            long f = 0;
            for (int i = 0; i < MINUTES; i++) {
                if (minutes[i] > minute - MINUTES && minutes[i] <= minute) {
                    c += calls[i];
                    f += failures[i];
                }
            }
            return new Stats(c, f, last);
        }
    }
}
