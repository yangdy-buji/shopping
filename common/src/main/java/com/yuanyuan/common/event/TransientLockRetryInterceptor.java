package com.yuanyuan.common.event;

import java.lang.reflect.Method;
import java.sql.SQLTransactionRollbackException;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ThreadLocalRandom;
import org.aopalliance.intercept.MethodInterceptor;
import org.aopalliance.intercept.MethodInvocation;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.aop.ProxyMethodInvocation;
import org.springframework.aop.support.AopUtils;
import org.springframework.core.annotation.AnnotatedElementUtils;
import org.springframework.dao.PessimisticLockingFailureException;

/**
 * 模块事件监听遇到数据库死锁或锁等待超时时，在新事务里重试整个监听调用。
 *
 * <p>{@code @ApplicationModuleListener} = 异步 + REQUIRES_NEW 事务 + 事务事件监听。本拦截器排在异步之后、事务之前：每次重试都是一个全新的事务
 * （上一次已整体回滚，含 {@link ConsumedEventGuard} 的去重登记），因此不会重复处理。重试用尽后照常抛出，事件发布登记保持未完成，由
 * EventPublicationMaintenanceJob 定期重投兜底。
 *
 * <p>并发处理同一订单的多个监听（如售后状态变化与退款、履约事件）按不同顺序更新同一组行时会互相死锁；MySQL 只回滚其中一个，立即重试即可成功
 * （迭代 4 设计变更 #12）。
 *
 * <p>不重跑的情况（review 跟进 C，变更 #191）：
 * <ul>
 *   <li>方法或类标注 {@link NoLockRetry}：监听器同步调用了尚不幂等的外部渠道，重跑会重复产生外部副作用；</li>
 *   <li>线程已被中断（应用关闭、执行器取消）：不再退避重试，原异常照常抛出并保留中断标志。</li>
 * </ul>
 */
public final class TransientLockRetryInterceptor implements MethodInterceptor {

    private static final Logger log = LoggerFactory.getLogger(TransientLockRetryInterceptor.class);

    private final int maxAttempts;
    private final long baseBackoffMillis;
    private final Map<ExclusionKey, Boolean> excluded = new ConcurrentHashMap<>();

    /** 缓存键：同一方法被不同子类继承时，类级注解可能不同。 */
    private record ExclusionKey(Method method, Class<?> targetClass) {}

    public TransientLockRetryInterceptor(int maxAttempts, long baseBackoffMillis) {
        if (maxAttempts < 1) {
            throw new IllegalArgumentException("maxAttempts must be >= 1");
        }
        this.maxAttempts = maxAttempts;
        this.baseBackoffMillis = baseBackoffMillis;
    }

    @Override
    public Object invoke(MethodInvocation invocation) throws Throwable {
        if (!(invocation instanceof ProxyMethodInvocation pmi) || isExcluded(invocation)) {
            return invocation.proceed();
        }
        for (int attempt = 1; ; attempt++) {
            try {
                // 每次用克隆重新走后续拦截器链（含事务拦截器）；同一个 invocation 二次 proceed 会跳过事务直接调目标
                return pmi.invocableClone().proceed();
            } catch (Throwable e) {
                if (attempt >= maxAttempts
                        || !isTransientLockFailure(e)
                        || Thread.currentThread().isInterrupted()) {
                    throw e;
                }
                log.warn(
                        "transient lock failure in listener {}.{}, retry {}/{}",
                        invocation.getMethod().getDeclaringClass().getSimpleName(),
                        invocation.getMethod().getName(),
                        attempt,
                        maxAttempts - 1);
                if (!sleep(attempt)) {
                    throw e; // 退避中被中断：停止重试
                }
            }
        }
    }

    /** 方法或其所在类标注了 {@link NoLockRetry}（按目标类上最具体的方法判断，结果按方法缓存）。 */
    private boolean isExcluded(MethodInvocation invocation) {
        Method method = invocation.getMethod();
        Object target = invocation.getThis();
        Class<?> targetClass = target == null ? method.getDeclaringClass() : AopUtils.getTargetClass(target);
        return excluded.computeIfAbsent(new ExclusionKey(method, targetClass), k -> {
            Method m = k.method();
            Class<?> type = k.targetClass();
            Method specific = AopUtils.getMostSpecificMethod(m, type);
            return AnnotatedElementUtils.hasAnnotation(specific, NoLockRetry.class)
                    || AnnotatedElementUtils.hasAnnotation(m, NoLockRetry.class)
                    || AnnotatedElementUtils.hasAnnotation(type, NoLockRetry.class);
        });
    }

    static boolean isTransientLockFailure(Throwable e) {
        for (Throwable t = e; t != null; t = t.getCause() == t ? null : t.getCause()) {
            if (t instanceof PessimisticLockingFailureException || t instanceof SQLTransactionRollbackException) {
                return true;
            }
        }
        return false;
    }

    /** 退避等待；被中断时恢复中断标志并返回 false。 */
    private boolean sleep(int attempt) {
        if (baseBackoffMillis <= 0) {
            return true;
        }
        long jitter = ThreadLocalRandom.current().nextLong(baseBackoffMillis + 1);
        try {
            Thread.sleep(baseBackoffMillis * attempt + jitter);
            return true;
        } catch (InterruptedException ie) {
            Thread.currentThread().interrupt();
            return false;
        }
    }
}
