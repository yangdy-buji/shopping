// 规则 spi-package-* 的反例 / 正例 fixture（semgrep --test .semgrep/）。不参与编译，CI 主扫描排除本目录。
package com.yuanyuan.plugin.fixture;

import java.lang.invoke.MethodHandles;
import java.lang.reflect.AccessibleObject;
import java.lang.reflect.Field;
import java.util.List;
import java.util.ServiceLoader;
import java.util.Timer;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import java.util.concurrent.Executors;
import java.util.concurrent.ForkJoinPool;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.StructuredTaskScope;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

class SpiPackageSandboxFixture {

    void exit() {
        // ruleid: spi-package-no-system-exit
        System.exit(1);
    }

    void runtimeExit() {
        // ruleid: spi-package-no-system-exit
        Runtime.getRuntime().exit(1);
    }

    void halt(Runtime runtime) {
        // ruleid: spi-package-no-system-exit
        runtime.halt(2);
    }

    void fineToThrow() {
        // ok: spi-package-no-system-exit
        throw new IllegalStateException("exit code 1 from upstream");
    }

    void threads(Runnable task) {
        // ruleid: spi-package-no-threads
        new Thread(task).start();
        // ruleid: spi-package-no-threads
        Thread.ofVirtual().start(task);
        // ruleid: spi-package-no-threads
        Thread.ofPlatform().daemon().start(task);
        // ruleid: spi-package-no-threads
        Thread.startVirtualThread(task);
    }

    // ruleid: spi-package-no-threads
    static class Worker extends Thread {
        @Override
        public void run() {}
    }

    void pools(Runnable task) {
        // ruleid: spi-package-no-threads
        Executors.newFixedThreadPool(4).submit(task);
        // ruleid: spi-package-no-threads
        Executors.newVirtualThreadPerTaskExecutor();
        // ruleid: spi-package-no-threads
        new ThreadPoolExecutor(1, 1, 1, TimeUnit.SECONDS, new LinkedBlockingQueue<>());
        // ruleid: spi-package-no-threads
        new ScheduledThreadPoolExecutor(1);
        // ruleid: spi-package-no-threads
        new ForkJoinPool(2);
        // ruleid: spi-package-no-threads
        ForkJoinPool.commonPool().execute(task);
        // ruleid: spi-package-no-threads
        new Timer(true);
    }

    void async(Runnable task, Executor executor, List<String> items) throws Exception {
        // ruleid: spi-package-no-threads
        CompletableFuture.runAsync(task);
        // ruleid: spi-package-no-threads
        CompletableFuture.supplyAsync(() -> "x", executor);
        // ruleid: spi-package-no-threads
        items.parallelStream().count();
        // ruleid: spi-package-no-threads
        try (var scope = StructuredTaskScope.open()) {
            scope.join();
        }
    }

    String sleepIsFine(long millis) throws InterruptedException {
        // ok: spi-package-no-threads
        Thread.sleep(millis);
        // ok: spi-package-no-threads
        return Thread.currentThread().getName() + CompletableFuture.completedFuture("done").join();
    }

    void reflection(ClassLoader loader) throws Exception {
        // ruleid: spi-package-no-platform-reflection
        Class.forName("com.yuanyuan.common.BizException");
        // ruleid: spi-package-no-platform-reflection
        Class.forName("com.yuanyuan.trade.application.OrderService", true, loader);
        // ruleid: spi-package-no-platform-reflection
        loader.loadClass("com.yuanyuan.spi.runtime.SpiInvoker");
        // ruleid: spi-package-no-platform-reflection
        MethodHandles.lookup().findClass("com.yuanyuan.spi.tck.PackageChecks");
        // ruleid: spi-package-no-platform-reflection
        Class.forName("com.yuanyuan.common.MoneyFormatter");
    }

    void allowedReflection(ClassLoader loader) throws Exception {
        // ok: spi-package-no-platform-reflection
        Class.forName("com.yuanyuan.spi.payment.PaymentProvider");
        // ok: spi-package-no-platform-reflection
        Class.forName("com.yuanyuan.common.Money");
        // ok: spi-package-no-platform-reflection
        loader.loadClass("com.yuanyuan.common.model.FulfillmentType");
        // ok: spi-package-no-platform-reflection
        loader.loadClass("com.yuanyuan.plugin.fixture.Mapper");
        // ok: spi-package-no-platform-reflection
        Class.forName("com.fasterxml.jackson.databind.ObjectMapper");
        // ok: spi-package-no-platform-reflection
        ServiceLoader.load(Runnable.class, loader);
    }

    void accessChecks(Field field, Object target) throws Exception {
        // ruleid: spi-package-no-suppress-access-checks
        field.setAccessible(true);
        // ruleid: spi-package-no-suppress-access-checks
        field.trySetAccessible();
        // ruleid: spi-package-no-suppress-access-checks
        AccessibleObject.setAccessible(new AccessibleObject[] {field}, true);
        // ruleid: spi-package-no-suppress-access-checks
        MethodHandles.privateLookupIn(target.getClass(), MethodHandles.lookup());
        // ok: spi-package-no-suppress-access-checks
        field.setAccessible(false);
    }
}
