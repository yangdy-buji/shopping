package com.yuanyuan.spi.runtime;

import com.yuanyuan.bmf.ExtensionInvoker;
import com.yuanyuan.bmf.cache.BmfCache;
import com.yuanyuan.bmf.core.SpiInvokeContext;
import com.yuanyuan.bmf.core.spi.ExtensionExecutor;
import com.yuanyuan.bmf.spec.Spi;
import com.yuanyuan.bmf.spec.SpiCallback;
import com.yuanyuan.bmf.trace.Execution;
import com.yuanyuan.bmf.trace.Trace;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Predicate;

/**
 * 一次业务扩展调用（{@link SpiInvoker#ext}）：经 bmf 调用器按业务身份链与场景选实现（当前身份的场景专属实现 → 当前身份的通用实现 →
 * 父身份 …… → 根 → 未声明身份的平台默认实现），每个实现经超时、异常边界、类加载器切换与指标。
 *
 * <p>扩展点接口不继承 bmf 的 {@code Spi}（契约只依赖 shop-spi-base），实现类继承 bmf 的 {@code BizExt} 并实现扩展点接口。bmf 自带的
 * 「用代理探测回调调用了哪个方法」要求扩展点是 {@code Spi}，所以这里自己探测（同样按回调的类缓存，首次见到时用代理执行一次回调），
 * 再交给执行器的 {@code doReduceExecute}，其后的处理与 bmf 的 {@code reduceExecute} 相同。
 *
 * <p><b>回调写成调用处直接的 lambda</b>，回调里除了调用一次扩展点方法不要有副作用：探测结果按（回调的类、扩展点）缓存，把回调再包一层
 * 通用 lambda 传进来时，同一扩展点的不同方法会共用第一次探测到的方法。
 */
public final class ExtCall<E> {

    private static final ClassValue<Map<Class<?>, Method>> METHODS = new ClassValue<>() {
        @Override
        protected Map<Class<?>, Method> computeValue(Class<?> type) {
            return new ConcurrentHashMap<>();
        }
    };

    private final ExtensionInvoker invoker;
    private final Class<E> point;
    private final SpiBizInstance instance;

    ExtCall(ExtensionInvoker invoker, Class<E> point, SpiBizInstance instance) {
        this.invoker = invoker;
        this.point = point;
        this.instance = instance;
    }

    /** 只执行优先级最高的一个实现；没有实现时为空。 */
    public <R> Optional<R> first(SpiCallback<E, R> callback) {
        return execute(callback, t -> true).stream().findFirst().map(Trace::getReturnValue);
    }

    /** 执行全部匹配的实现，按优先级返回各自的结果。 */
    public <R> List<R> all(SpiCallback<E, R> callback) {
        return execute(callback, t -> false).stream().map(Trace::getReturnValue).toList();
    }

    /** 依次执行，返回第一个非空结果。 */
    public <R> Optional<R> firstNonNull(SpiCallback<E, R> callback) {
        return execute(callback, t -> t.getReturnValue() != null).stream()
                .findFirst()
                .map(Trace::getReturnValue);
    }

    /**
     * 运行时内部入口（{@code ExtensionExecutor} 门面用，不是给业务代码的 API）：调用的扩展点方法由调用方给出（不探测回调），按 {@code breaker}
     * 提前结束；返回每个已执行实现的记录（含失败的，失败不抛出，由调用方按扩展点的失败策略处理）。选择阶段的异常照常翻译后抛出。
     */
    @SuppressWarnings({"unchecked", "rawtypes"})
    public <R> List<Trace<Spi, R>> traces(Method method, SpiCallback<E, R> callback, Predicate<Trace> breaker) {
        ExtensionExecutor executor = invoker.executor();
        try {
            Execution<Spi, R> execution;
            try {
                execution = executor.doReduceExecute(
                        (Class) point,
                        instance,
                        new SpiInvokeContext(method, null, instance),
                        (SpiCallback) callback,
                        breaker);
            } finally {
                BmfCache.instance().clear();
            }
            return execution.stream().toList();
        } catch (Throwable e) {
            throw SpiExceptions.forExtension(e, point.getName() + "#" + method.getName());
        }
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    private <R> Execution<Spi, R> execute(SpiCallback<E, R> callback, Predicate<Trace> breaker) {
        Method method = discover(callback);
        ExtensionExecutor executor = invoker.executor();
        try {
            Execution<Spi, R> execution;
            try {
                execution = executor.doReduceExecute(
                        (Class) point,
                        instance,
                        new SpiInvokeContext(method, null, instance),
                        (SpiCallback) callback,
                        breaker);
            } finally {
                BmfCache.instance().clear();
            }
            executor.processExecution(execution);
            execution.removeDisabledOrErrorTrace();
            return execution;
        } catch (Throwable e) {
            throw SpiExceptions.forExtension(e, point.getName() + "#" + method.getName());
        }
    }

    private Method discover(SpiCallback<E, ?> callback) {
        Map<Class<?>, Method> known = METHODS.get(callback.getClass());
        Method cached = known.get(point);
        if (cached != null) {
            return cached;
        }
        Method[] seen = new Method[1];
        Object probe = Proxy.newProxyInstance(point.getClassLoader(), new Class<?>[] {point}, (proxy, m, args) -> {
            if (m.getDeclaringClass() != Object.class) {
                seen[0] = m;
            }
            return defaultValue(m.getReturnType());
        });
        try {
            callback.apply(point.cast(probe));
        } catch (RuntimeException ignored) {
            // 探测阶段回调访问代理返回值（null）时的异常可以忽略，只要记下了调用的方法
        }
        if (seen[0] == null) {
            throw new IllegalArgumentException("callback does not call any method of " + point.getName());
        }
        known.put(point, seen[0]);
        return seen[0];
    }

    private static Object defaultValue(Class<?> type) {
        if (!type.isPrimitive() || type == void.class) {
            return null;
        }
        if (type == boolean.class) {
            return false;
        }
        if (type == char.class) {
            return '\0';
        }
        if (type == long.class) {
            return 0L;
        }
        if (type == float.class) {
            return 0f;
        }
        if (type == double.class) {
            return 0d;
        }
        if (type == byte.class) {
            return (byte) 0;
        }
        if (type == short.class) {
            return (short) 0;
        }
        return 0;
    }
}
