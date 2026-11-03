package com.yuanyuan.common.event;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.sql.SQLTransactionRollbackException;
import java.util.concurrent.atomic.AtomicInteger;
import org.aopalliance.intercept.MethodInterceptor;
import org.junit.jupiter.api.Test;
import org.springframework.aop.framework.ProxyFactory;
import org.springframework.aop.support.DefaultPointcutAdvisor;
import org.springframework.aop.support.annotation.AnnotationMatchingPointcut;
import org.springframework.dao.DeadlockLoserDataAccessException;
import org.springframework.modulith.events.ApplicationModuleListener;

class TransientLockRetryInterceptorTest {

    static class Listener {
        final AtomicInteger calls = new AtomicInteger();
        int failTimes;
        RuntimeException failure = new DeadlockLoserDataAccessException("deadlock", null);

        @ApplicationModuleListener
        public void on(String event) {
            if (calls.incrementAndGet() <= failTimes) {
                throw failure;
            }
        }

        @ApplicationModuleListener
        @NoLockRetry
        public void external(String event) {
            calls.incrementAndGet();
            throw failure;
        }

        public void plain() {
            calls.incrementAndGet();
            throw new DeadlockLoserDataAccessException("deadlock", null);
        }
    }

    /** 整个类标注 NoLockRetry：类内所有监听都不重跑。 */
    @NoLockRetry
    static class MailListener extends Listener {}

    /** 模拟事务拦截器：记录开启次数，验证每次重试都重新走后续拦截器链。 */
    static final class CountingTx implements MethodInterceptor {
        final AtomicInteger begins = new AtomicInteger();

        @Override
        public Object invoke(org.aopalliance.intercept.MethodInvocation inv) throws Throwable {
            begins.incrementAndGet();
            return inv.proceed();
        }
    }

    @Test
    void annotatedMethodOrClassIsNotRerun() {
        Listener target = new Listener();
        assertThatThrownBy(() -> proxy(target, new CountingTx(), 4).external("e"))
                .isInstanceOf(DeadlockLoserDataAccessException.class);
        assertThat(target.calls).hasValue(1);

        MailListener mail = new MailListener();
        mail.failTimes = 10;
        CountingTx tx = new CountingTx();
        assertThatThrownBy(() -> proxy(mail, tx, 4).on("e")).isInstanceOf(DeadlockLoserDataAccessException.class);
        assertThat(mail.calls).hasValue(1);
        assertThat(tx.begins).hasValue(1);
    }

    @Test
    void interruptedThreadStopsRetryingAndKeepsTheFlag() {
        Listener target = new Listener();
        target.failTimes = 10;
        Thread.currentThread().interrupt();
        try {
            assertThatThrownBy(() -> proxy(target, new CountingTx(), 4).on("e"))
                    .isInstanceOf(DeadlockLoserDataAccessException.class);
            assertThat(target.calls).hasValue(1);
            assertThat(Thread.currentThread().isInterrupted()).isTrue();
        } finally {
            Thread.interrupted();
        }
    }

    @Test
    void interruptDuringBackoffStopsRetrying() throws Exception {
        Listener target = new Listener();
        target.failTimes = 10;
        ProxyFactory pf = new ProxyFactory(target);
        pf.setProxyTargetClass(true);
        pf.addAdvisor(new DefaultPointcutAdvisor(
                AnnotationMatchingPointcut.forMethodAnnotation(ApplicationModuleListener.class),
                new TransientLockRetryInterceptor(4, 60_000)));
        Listener proxy = (Listener) pf.getProxy();
        java.util.concurrent.atomic.AtomicReference<Throwable> thrown =
                new java.util.concurrent.atomic.AtomicReference<>();
        Thread t = new Thread(() -> {
            try {
                proxy.on("e");
            } catch (Throwable e) {
                thrown.set(e);
            }
        });
        t.start();
        while (target.calls.get() < 1 || t.getState() != Thread.State.TIMED_WAITING) {
            Thread.onSpinWait();
        }
        t.interrupt();
        t.join(10_000);
        assertThat(t.isAlive()).isFalse();
        assertThat(thrown.get()).isInstanceOf(DeadlockLoserDataAccessException.class);
        assertThat(target.calls).hasValue(1);
    }

    private Listener proxy(Listener target, CountingTx tx, int maxAttempts) {
        ProxyFactory pf = new ProxyFactory(target);
        pf.setProxyTargetClass(true);
        pf.addAdvisor(new DefaultPointcutAdvisor(
                AnnotationMatchingPointcut.forMethodAnnotation(ApplicationModuleListener.class),
                new TransientLockRetryInterceptor(maxAttempts, 0)));
        pf.addAdvice(tx);
        return (Listener) pf.getProxy();
    }

    @Test
    void retriesDeadlockInANewTransactionUntilSuccess() {
        Listener target = new Listener();
        target.failTimes = 2;
        CountingTx tx = new CountingTx();
        proxy(target, tx, 4).on("e");
        assertThat(target.calls).hasValue(3);
        assertThat(tx.begins).hasValue(3);
    }

    @Test
    void givesUpAfterMaxAttemptsAndRethrows() {
        Listener target = new Listener();
        target.failTimes = 10;
        CountingTx tx = new CountingTx();
        assertThatThrownBy(() -> proxy(target, tx, 3).on("e")).isInstanceOf(DeadlockLoserDataAccessException.class);
        assertThat(target.calls).hasValue(3);
    }

    @Test
    void doesNotRetryOtherFailures() {
        Listener target = new Listener();
        target.failTimes = 10;
        target.failure = new IllegalStateException("business");
        assertThatThrownBy(() -> proxy(target, new CountingTx(), 4).on("e")).isInstanceOf(IllegalStateException.class);
        assertThat(target.calls).hasValue(1);
    }

    @Test
    void recognisesWrappedSqlRollbackAndIgnoresUnannotatedMethods() {
        assertThat(TransientLockRetryInterceptor.isTransientLockFailure(
                        new RuntimeException(new SQLTransactionRollbackException("Deadlock found"))))
                .isTrue();
        assertThat(TransientLockRetryInterceptor.isTransientLockFailure(new RuntimeException("x")))
                .isFalse();
        Listener target = new Listener();
        assertThatThrownBy(() -> proxy(target, new CountingTx(), 4).plain())
                .isInstanceOf(DeadlockLoserDataAccessException.class);
        assertThat(target.calls).hasValue(1);
        assertThatThrownBy(() -> new TransientLockRetryInterceptor(0, 0)).isInstanceOf(IllegalArgumentException.class);
    }
}
