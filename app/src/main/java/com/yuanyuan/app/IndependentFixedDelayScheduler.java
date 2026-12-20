package com.yuanyuan.app;

import java.time.Duration;
import java.time.Instant;
import java.util.concurrent.Delayed;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import org.springframework.scheduling.concurrent.SimpleAsyncTaskScheduler;

/**
 * 定时任务调度器：在 {@link SimpleAsyncTaskScheduler}（每次执行起一个线程，虚拟线程下并发不受限）的基础上，让固定间隔
 * （{@code fixedDelay}）任务也各自独立执行。
 *
 * <p>Spring 的实现为了保持“上一次结束后再等间隔”的语义，把所有 fixedDelay 任务放在唯一的调度线程上执行；这条线程同时负责触发
 * cron 与 fixedRate 任务。于是任何一个 fixedDelay 任务跑得久（回填、索引引导、手工任务轮询），其余 fixedDelay 任务和全部 cron
 * 任务的触发都被拖住——每分钟的关单、事件补投、支付查单都在其中（全局 review 2026-12-19 R-01）。
 *
 * <p>这里改为：每个 fixedDelay 任务的每次执行都作为一次性任务派发到自己的线程，执行结束（不论成败）后再按间隔登记下一次。
 * “上一次结束后再等间隔、同一任务不重入”的语义不变，任务之间互不阻塞。异常照旧交给调度器的错误处理（记录日志，不影响下一次）。
 */
public class IndependentFixedDelayScheduler extends SimpleAsyncTaskScheduler {

    @Override
    public ScheduledFuture<?> scheduleWithFixedDelay(Runnable task, Instant startTime, Duration delay) {
        FixedDelayRun run = new FixedDelayRun(task, delay);
        run.scheduleAt(startTime);
        return run;
    }

    @Override
    public ScheduledFuture<?> scheduleWithFixedDelay(Runnable task, Duration delay) {
        return scheduleWithFixedDelay(task, getClock().instant(), delay);
    }

    private ScheduledFuture<?> once(Runnable task, Instant at) {
        return super.schedule(task, at);
    }

    /** 一个固定间隔任务：当前这一次的句柄 + 取消标记；对外表现为一个周期任务的句柄。 */
    private final class FixedDelayRun implements ScheduledFuture<Object> {

        private final Runnable task;
        private final Duration delay;
        private volatile ScheduledFuture<?> current;
        private volatile boolean cancelled;

        FixedDelayRun(Runnable task, Duration delay) {
            this.task = task;
            this.delay = delay;
        }

        void scheduleAt(Instant at) {
            if (cancelled) {
                return;
            }
            try {
                ScheduledFuture<?> next = once(this::runOnce, at);
                current = next;
                if (cancelled) {
                    next.cancel(false);
                }
            } catch (RejectedExecutionException e) {
                cancelled = true; // 调度器已关闭：不再登记下一次
            }
        }

        private void runOnce() {
            try {
                task.run();
            } finally {
                scheduleAt(getClock().instant().plus(delay));
            }
        }

        @Override
        public boolean cancel(boolean mayInterruptIfRunning) {
            cancelled = true;
            ScheduledFuture<?> c = current;
            if (c != null) {
                c.cancel(mayInterruptIfRunning);
            }
            return true;
        }

        @Override
        public boolean isCancelled() {
            return cancelled;
        }

        @Override
        public boolean isDone() {
            return cancelled;
        }

        @Override
        public long getDelay(TimeUnit unit) {
            ScheduledFuture<?> c = current;
            return c == null ? 0 : c.getDelay(unit);
        }

        @Override
        public int compareTo(Delayed other) {
            return Long.compare(getDelay(TimeUnit.NANOSECONDS), other.getDelay(TimeUnit.NANOSECONDS));
        }

        @Override
        public Object get() throws InterruptedException, ExecutionException {
            ScheduledFuture<?> c = current;
            return c == null ? null : c.get();
        }

        @Override
        public Object get(long timeout, TimeUnit unit)
                throws InterruptedException, ExecutionException, TimeoutException {
            ScheduledFuture<?> c = current;
            return c == null ? null : c.get(timeout, unit);
        }
    }
}
