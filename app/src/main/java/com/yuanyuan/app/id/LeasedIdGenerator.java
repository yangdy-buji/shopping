package com.yuanyuan.app.id;

import com.baomidou.mybatisplus.core.incrementer.DefaultIdentifierGenerator;
import com.baomidou.mybatisplus.core.incrementer.IdentifierGenerator;
import com.yuanyuan.common.id.IdGenerator;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.function.LongSupplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.health.contributor.Health;
import org.springframework.boot.health.contributor.HealthIndicator;
import org.springframework.context.SmartLifecycle;

/**
 * 雪花 id 生成器：worker id 来自数据库租约（{@link WorkerIdLease}），同时作为 MyBatis-Plus 的 IdentifierGenerator。
 *
 * <p>安全规则：续约发现租约被抢走，或距上次成功续约已超过“租约时长 − 安全余量”（数据库不可达、进程长时间停顿），
 * 立即停止发号并让健康检查失败，宁可报错也不发重复 id。
 */
class LeasedIdGenerator implements IdGenerator, IdentifierGenerator, SmartLifecycle, HealthIndicator {

    private static final Logger log = LoggerFactory.getLogger(LeasedIdGenerator.class);

    private final WorkerIdLease lease;
    private final long renewIntervalNanos;
    private final long maxSilenceNanos;
    private final LongSupplier nanoClock;

    private volatile DefaultIdentifierGenerator delegate;
    private volatile int workerId = -1;
    private volatile long lastRenewedNanos;
    private volatile String failure;
    private ScheduledExecutorService renewer;

    LeasedIdGenerator(WorkerIdLease lease, long renewIntervalNanos, long maxSilenceNanos, LongSupplier nanoClock) {
        if (maxSilenceNanos <= renewIntervalNanos) {
            throw new IllegalArgumentException("lease safety window must be longer than the renew interval");
        }
        this.lease = lease;
        this.renewIntervalNanos = renewIntervalNanos;
        this.maxSilenceNanos = maxSilenceNanos;
        this.nanoClock = nanoClock;
    }

    // ---------- 发号 ----------

    @Override
    public long nextId() {
        DefaultIdentifierGenerator d = delegate;
        if (d == null) {
            throw new IllegalStateException("id generator not started: no worker id lease");
        }
        String reason = failure;
        if (reason == null && nanoClock.getAsLong() - lastRenewedNanos > maxSilenceNanos) {
            reason = "worker id lease not renewed within the safety window";
        }
        if (reason != null) {
            throw new IllegalStateException("id generation stopped: " + reason);
        }
        return d.nextId(null);
    }

    @Override
    public Number nextId(Object entity) {
        return nextId();
    }

    int workerId() {
        return workerId;
    }

    // ---------- 租约 ----------

    synchronized void acquire() {
        int id = lease.acquire()
                .orElseThrow(() -> new IllegalStateException(
                        "no free worker id: all " + (WorkerIdLease.MAX_WORKER_ID + 1) + " leases are held"));
        workerId = id;
        lastRenewedNanos = nanoClock.getAsLong();
        failure = null;
        delegate = new DefaultIdentifierGenerator(id & 31, id >> 5);
        log.info("acquired worker id lease: workerId={}, instance={}", id, lease.instanceId());
    }

    /** 由定时线程调用；也供测试直接触发。 */
    void renew() {
        if (workerId < 0 || failure != null) {
            return;
        }
        try {
            if (lease.renew(workerId)) {
                lastRenewedNanos = nanoClock.getAsLong();
            } else {
                failure = "worker id lease " + workerId + " was taken over by another instance";
                log.error("{}; id generation stopped", failure);
            }
        } catch (RuntimeException e) {
            // 数据库暂时不可达：继续重试，超过安全窗口后 nextId 自动拒绝
            log.warn("worker id lease renewal failed, will retry: {}", e.toString());
        }
    }

    void release() {
        if (workerId >= 0 && failure == null) {
            try {
                lease.release(workerId);
            } catch (RuntimeException e) {
                log.warn("worker id lease release failed (it will expire by itself): {}", e.toString());
            }
        }
        delegate = null;
    }

    // ---------- 生命周期：在 Flyway（local / 测试环境）之后启动 ----------

    @Override
    public void start() {
        acquire();
        renewer = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "id-lease-renew");
            t.setDaemon(true);
            return t;
        });
        renewer.scheduleWithFixedDelay(this::renew, renewIntervalNanos, renewIntervalNanos, TimeUnit.NANOSECONDS);
    }

    @Override
    public void stop() {
        if (renewer != null) {
            renewer.shutdownNow();
            renewer = null;
        }
        release();
    }

    @Override
    public boolean isRunning() {
        return renewer != null;
    }

    /** 尽早启动、最后停止：其他组件停机时仍可能需要发号。 */
    @Override
    public int getPhase() {
        return Integer.MIN_VALUE + 1000;
    }

    // ---------- 健康检查 ----------

    @Override
    public Health health() {
        try {
            nextIdAllowed();
            return Health.up().withDetail("workerId", workerId).build();
        } catch (IllegalStateException e) {
            return Health.down().withDetail("reason", e.getMessage()).build();
        }
    }

    private void nextIdAllowed() {
        if (delegate == null) {
            throw new IllegalStateException("no worker id lease");
        }
        if (failure != null) {
            throw new IllegalStateException(failure);
        }
        if (nanoClock.getAsLong() - lastRenewedNanos > maxSilenceNanos) {
            throw new IllegalStateException("lease not renewed within the safety window");
        }
    }
}
