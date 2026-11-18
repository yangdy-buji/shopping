package com.yuanyuan.spi.runtime.plugin;

import java.time.Duration;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.SmartLifecycle;

/**
 * 包的启停状态与 sys_config 对齐（平台 SPI 计划 R6，变更 platform-spi #272）。
 *
 * <p>停用的包 code 存在 sys_config 的 {@value #CONFIG_KEY}（逗号分隔，按 code 排序；只经管理后台「扩展与接入」改，参数页不列出）。
 * 每个实例（web、worker、多副本）各自加载同一批包，所以每个实例都要按这份清单启停：
 * <ul>
 *   <li>启动时（在 Web 服务开始接请求之前）对齐一次：重启后保持停用；
 *   <li>之后每隔 {@code shop.spi.state-sync-interval}（缺省 15 秒）对齐一次：后台在某个 web 实例上停用后，其他实例最迟一个间隔内跟上
 *       （直接读表，不经 sys_config 快照）；
 *   <li>后台改完提交后在处理请求的实例上立即调 {@link #reconcile()}：本实例马上生效。
 * </ul>
 * 只动 ACTIVE ↔ DISABLED；加载失败（FAILED）的包不受清单影响。读 sys_config 失败时记日志、保持现状，下一轮再试。
 * worker 才开 Spring 调度，web 也要对齐，所以用自己的单线程守护调度器，不用 {@code @Scheduled}。
 */
public final class SpiPackageStates implements SmartLifecycle {

    public static final String CONFIG_KEY = "spi.packages.disabled";

    /**
     * 停用清单的来源（由应用装配：app 经平台配置 {@code SpiPackageStateApi} 直接读 sys_config 这一行）。不经 {@code SysConfig} 的
     * 30 秒进程快照：一是对齐更快，二是启动阶段不提前加载共享快照（会让启动后直接改表的参数 30 秒内读不到）。
     */
    @FunctionalInterface
    public interface DisabledListSource {
        /** 停用清单原文（逗号分隔）；没有这一行为空。 */
        Optional<String> disabledList();
    }

    private static final Logger log = LoggerFactory.getLogger(SpiPackageStates.class);

    private final SpiPackages packages;
    private final Supplier<Optional<String>> disabledSource;
    private final Duration interval;
    private volatile ScheduledExecutorService scheduler;

    /** @param disabledSource 读 sys_config 的 {@value #CONFIG_KEY}（没有这一行为空） */
    public SpiPackageStates(SpiPackages packages, Supplier<Optional<String>> disabledSource, Duration interval) {
        this.packages = packages;
        this.disabledSource = disabledSource;
        this.interval = interval;
    }

    /** 解析停用清单：逗号或空白分隔，去重排序。 */
    public static Set<String> parse(String value) {
        if (value == null || value.isBlank()) {
            return Set.of();
        }
        return Arrays.stream(value.split("[,\\s]+"))
                .map(String::trim)
                .filter(s -> !s.isEmpty())
                .collect(Collectors.toCollection(TreeSet::new));
    }

    /** 停用清单的存储写法（按 code 排序、逗号分隔）。 */
    public static String format(Set<String> codes) {
        return String.join(",", new TreeSet<>(codes));
    }

    /**
     * 按 sys_config 里的清单启停本实例的包。
     *
     * @return 本次改变了状态的包 code（读清单失败时为空）
     */
    public synchronized List<String> reconcile() {
        Set<String> disabled;
        try {
            disabled = parse(disabledSource.get().orElse(""));
        } catch (RuntimeException e) {
            log.warn("cannot read {} to reconcile SPI package states: {}", CONFIG_KEY, e.toString());
            return List.of();
        }
        List<String> changed = new java.util.ArrayList<>();
        for (PackageStatus s : packages.statuses()) {
            boolean wantDisabled = disabled.contains(s.code());
            if (wantDisabled && s.state() == PackageStatus.State.ACTIVE) {
                packages.disable(s.code());
                changed.add(s.code());
            } else if (!wantDisabled && s.state() == PackageStatus.State.DISABLED) {
                if (packages.enable(s.code())) {
                    changed.add(s.code());
                }
            }
        }
        if (!changed.isEmpty()) {
            log.info("SPI package states reconciled with {}: changed {}", CONFIG_KEY, changed);
        }
        return List.copyOf(changed);
    }

    @Override
    public synchronized void start() {
        reconcile();
        ScheduledExecutorService s = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "spi-package-states");
            t.setDaemon(true);
            return t;
        });
        long millis = Math.max(1_000, interval.toMillis());
        s.scheduleWithFixedDelay(this::safeReconcile, millis, millis, TimeUnit.MILLISECONDS);
        scheduler = s;
    }

    private void safeReconcile() {
        try {
            reconcile();
        } catch (RuntimeException e) {
            log.warn("SPI package state reconcile failed", e);
        }
    }

    @Override
    public synchronized void stop() {
        ScheduledExecutorService s = scheduler;
        scheduler = null;
        if (s != null) {
            s.shutdownNow();
        }
    }

    @Override
    public boolean isRunning() {
        return scheduler != null;
    }

    /** 早于 Web 服务启动（Web 服务的生命周期阶段接近 Integer.MAX_VALUE）。 */
    @Override
    public int getPhase() {
        return 0;
    }
}
