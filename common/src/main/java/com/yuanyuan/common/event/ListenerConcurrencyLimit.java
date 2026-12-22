package com.yuanyuan.common.event;

import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Duration;
import java.util.concurrent.Semaphore;
import java.util.concurrent.atomic.AtomicInteger;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.task.TaskDecorator;

/**
 * 事件监听器的并发上限（变更 iteration-5 #454）。一个事件扇出到约 10 个监听器，无上限的虚拟线程同时抢连接，等不到连接的事务打开失败，事件留未完成，要等 5 分钟补投（#306）。
 *
 * <p>限制放在任务内部：提交方（发布事务提交后的请求线程）立刻返回，每个任务有自己的虚拟线程，排队时停在信号量上，不占连接、不占平台线程。
 * 不用 {@code SimpleAsyncTaskExecutor.setConcurrencyLimit}：它在 {@code execute} 里阻塞提交方，就是对请求线程反压。
 * 排队只在内存里；进程退出时没跑的事件在事件发布登记里仍是未完成，照常补投。
 *
 * <p>指标 {@code shop_event_listener_active}、{@code shop_event_listener_waiting}。
 */
public final class ListenerConcurrencyLimit implements TaskDecorator {

    private static final Logger log = LoggerFactory.getLogger(ListenerConcurrencyLimit.class);

    private final Semaphore permits;
    private final AtomicInteger active = new AtomicInteger();
    private final AtomicInteger waiting = new AtomicInteger();
    /** 停机中：拿到名额的任务不再开跑（{@link #stopStarting()}）。 */
    private volatile boolean stopping;

    /** @param meters 可为空（单测） */
    public ListenerConcurrencyLimit(int limit, MeterRegistry meters) {
        this(limit, meters, "shop.event.listener");
    }

    /**
     * @param metricPrefix 指标名前缀：缺省通道 {@code shop.event.listener}，慢监听器通道 {@code shop.event.listener.slow}（各自一组 active / waiting）
     */
    public ListenerConcurrencyLimit(int limit, MeterRegistry meters, String metricPrefix) {
        if (limit < 1) {
            throw new IllegalArgumentException("listener concurrency limit must be positive");
        }
        this.permits = new Semaphore(limit, true);
        if (meters != null) {
            Gauge.builder(metricPrefix + ".active", active, AtomicInteger::get)
                    .description("Event listeners currently running")
                    .register(meters);
            Gauge.builder(metricPrefix + ".waiting", waiting, AtomicInteger::get)
                    .description("Event listeners queued behind the concurrency limit")
                    .register(meters);
        }
    }

    @Override
    public Runnable decorate(Runnable task) {
        return () -> {
            waiting.incrementAndGet();
            try {
                permits.acquire();
            } catch (InterruptedException e) {
                // 进程退出：不执行，事件保持未完成
                Thread.currentThread().interrupt();
                log.info("event listener not started: interrupted while queued");
                return;
            } finally {
                waiting.decrementAndGet();
            }
            // 先计入 active 再看停止标志：awaitIdle 看到 0 时不会还有任务处在“已检查、未计入”的空档
            active.incrementAndGet();
            try {
                if (stopping) {
                    // 停机中：不开跑，事件登记留在 PUBLISHED / RESUBMITTED，由过期检查转 FAILED 后补投
                    log.info("event listener not started: shutting down");
                    return;
                }
                task.run();
            } finally {
                active.decrementAndGet();
                permits.release();
            }
        };
    }

    /**
     * 优雅停机第一步（review 2026-12-21 S4）：之后拿到名额的任务（排队中的、新提交的）不再开跑；已在跑的不受影响。
     * 不关执行器：发布方在提交后投递，执行器拒收会把异常抛给已提交的请求。
     */
    public void stopStarting() {
        stopping = true;
    }

    /**
     * 恢复开跑：上下文停止后又启动时调用（Spring 测试框架暂停再启用缓存的上下文、运维 stop / start）。
     * 不复位的话之后拿到名额的监听器全部被静默跳过。
     */
    public void resumeStarting() {
        stopping = false;
    }

    /**
     * 等在跑的监听器结束，最多 {@code timeout}。不中断它们（中断会打断进行中的 JDBC 调用）；超时的随进程退出，登记照常补投。
     *
     * @return 到期前全部结束返回 true
     */
    public boolean awaitIdle(Duration timeout) throws InterruptedException {
        long deadline = System.nanoTime() + timeout.toNanos();
        while (active.get() > 0) {
            if (System.nanoTime() >= deadline) {
                return false;
            }
            Thread.sleep(20);
        }
        return true;
    }

    public int active() {
        return active.get();
    }

    public int waiting() {
        return waiting.get();
    }
}
