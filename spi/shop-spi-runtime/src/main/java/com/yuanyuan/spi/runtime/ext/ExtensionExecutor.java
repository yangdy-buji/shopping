package com.yuanyuan.spi.runtime.ext;

import com.yuanyuan.bmf.core.InvocationException;
import com.yuanyuan.bmf.spec.Spi;
import com.yuanyuan.bmf.trace.Trace;
import com.yuanyuan.common.BizException;
import com.yuanyuan.spi.BizContext;
import com.yuanyuan.spi.ext.ExecutionPolicy;
import com.yuanyuan.spi.ext.ExtensionPoint;
import com.yuanyuan.spi.ext.ExtensionPointSpec;
import com.yuanyuan.spi.ext.FailureMode;
import com.yuanyuan.spi.runtime.SpiExceptions;
import com.yuanyuan.spi.runtime.SpiInvoker;
import io.micrometer.core.instrument.MeterRegistry;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.lang.reflect.Proxy;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.BiFunction;
import java.util.function.Consumer;
import java.util.function.Function;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.SmartInitializingSingleton;

/**
 * 扩展点执行器（专题“模型扩展与打标”§9.2、§9.5）：按扩展点声明的策略执行匹配的实现，无匹配时调用方走默认逻辑。
 *
 * <p>平台 SPI 计划 R3 起是 {@link SpiInvoker} 的门面（类名与公开方法保留，调用点改为传 {@link BizContext}）：每次调用经
 * {@code SpiInvoker.ext(扩展点, biz)} 由 bmf 执行器沿业务身份链选实现（子身份上的业务包 → …… → 根身份 {@code 2c} 上的
 * {@link PlatformDefaultPackage}），每个实现经调用防护（超时、异常边界、类加载器与 MDC）与指标 {@code shop.spi.calls}；匹配条件、顺序与
 * 失败策略的口径与 R3 之前相同：
 *
 * <ul>
 *   <li>FIRST_MATCH：第一个命中实现的结果（结果为空也不再往下找）；它失败且声明跳过时为空，调用方走默认逻辑。
 *   <li>ALL：全部命中实现依次执行，返回非空结果；声明拒绝时第一个失败即抛出（后面的不执行），声明跳过时跳过失败的实现。
 *   <li>REDUCE：按顺序依次加工上一步结果；跳过时保留上一步结果。
 *   <li>超时（{@link ExtensionPointSpec#timeoutMs()}）按失败策略处理：拒绝时抛「结果未知」的 {@code SpiException}，跳过时当作这个实现没有结果。
 *       {@code inTransaction = true}（缺省）的扩展点在调用线程上执行，返回后判定；{@code false} 的在虚拟线程上执行，超时立即中断。
 *   <li>实现抛出的运行时异常原样抛给调用方（拒绝时）。
 * </ul>
 * 启动校验见 {@link PlatformDefaultPackage}。原指标 {@code shop.extension.calls{point, impl, match, outcome=hit|error|slow}} 与
 * {@code shop.extension.duration} 保留一个版本（避免看板断档），之后以 {@code shop.spi.*} 为准。
 *
 * <p>与设计的差异（变更 iteration-5 #500，R3 后仍成立的部分）：“引用未注册的 code 启动失败”由守护测试核对；调用方不传策略，这里按方法校验。
 */
public final class ExtensionExecutor implements SmartInitializingSingleton {

    private static final Logger log = LoggerFactory.getLogger(ExtensionExecutor.class);
    private static final String CALLS = "shop.extension.calls";
    private static final String DURATION = "shop.extension.duration";

    private static final ClassValue<Map<Class<?>, Method>> PROBED = new ClassValue<>() {
        @Override
        protected Map<Class<?>, Method> computeValue(Class<?> type) {
            return new ConcurrentHashMap<>();
        }
    };

    private final SpiInvoker invoker;
    private final PlatformDefaultPackage platform;
    private final ScenePackages scenes;
    private final MeterRegistry meters;
    private final Map<Class<?>, Boolean> registeredTimeouts = new ConcurrentHashMap<>();

    private ExtensionExecutor(
            SpiInvoker invoker, PlatformDefaultPackage platform, ScenePackages scenes, MeterRegistry meters) {
        this.invoker = invoker;
        this.platform = platform;
        this.scenes = scenes;
        this.meters = meters;
    }

    /** Spring 装配：单例就绪后才收集实现并校验（{@link #afterSingletonsInstantiated}）。 */
    public static ExtensionExecutor deferred(
            SpiInvoker invoker, PlatformDefaultPackage platform, MeterRegistry meters) {
        return deferred(invoker, platform, ScenePackages.none(), meters);
    }

    /** Spring 装配（含场景包，平台 SPI 计划 R4）：{@code scenes} 的业务包须已加进 {@code invoker} 的业务包来源。 */
    public static ExtensionExecutor deferred(
            SpiInvoker invoker, PlatformDefaultPackage platform, ScenePackages scenes, MeterRegistry meters) {
        return new ExtensionExecutor(invoker, platform, scenes, meters);
    }

    /** 单测与纯函数入口：立即校验，内部建一个只跑业务扩展的 {@link SpiInvoker}（业务包只有这些实现组成的平台默认包）。 */
    public static ExtensionExecutor of(Collection<? extends ExtensionPoint> impls) {
        return of(impls, ScenePackages.none());
    }

    /**
     * 单测与纯函数入口（含场景包，平台 SPI 计划 R4）：平台默认实现加场景包（{@link ScenePackages#of}，不经包目录），业务包来源是平台默认包与
     * 各场景包。
     */
    public static ExtensionExecutor of(Collection<? extends ExtensionPoint> impls, ScenePackages scenes) {
        PlatformDefaultPackage platform = PlatformDefaultPackage.of(List.copyOf(impls));
        List<com.yuanyuan.bmf.plugin.BusinessPlugin> plugins = new ArrayList<>();
        plugins.add(platform);
        plugins.addAll(scenes.plugins());
        ExtensionExecutor e = new ExtensionExecutor(SpiInvoker.forExtensions(plugins), platform, scenes, null);
        e.afterSingletonsInstantiated();
        return e;
    }

    public static ExtensionExecutor of(ExtensionPoint... impls) {
        return of(List.of(impls));
    }

    @Override
    public void afterSingletonsInstantiated() {
        platform.points().forEach((point, p) -> registerTimeouts(point, p.spec()));
        scenes.points().forEach(this::registerTimeouts);
    }

    /** FIRST_MATCH：第一个命中实现的结果；没有命中（或跳过）为空，调用方走默认逻辑。 */
    public <E extends ExtensionPoint, R> Optional<R> first(Class<E> point, BizContext biz, Function<E, R> call) {
        ExtensionPointSpec spec = spec(point, ExecutionPolicy.FIRST_MATCH);
        Method method = method(point, call.getClass(), call::apply);
        List<Trace<Spi, R>> traces = invoker.ext(point, biz).traces(method, call::apply, t -> true);
        for (Trace<Spi, R> t : traces) {
            if (t.isDisabled()) {
                continue;
            }
            if (outcome(point, spec, method, t)) {
                return Optional.ofNullable(t.getReturnValue());
            }
            return Optional.empty();
        }
        return Optional.empty();
    }

    /** ALL：全部命中实现依次执行，返回非空结果（校验类约定：有结果即拒绝，由调用方判定）。 */
    public <E extends ExtensionPoint, R> List<R> all(Class<E> point, BizContext biz, Function<E, R> call) {
        ExtensionPointSpec spec = spec(point, ExecutionPolicy.ALL);
        Method method = method(point, call.getClass(), call::apply);
        List<R> out = new ArrayList<>();
        for (Trace<Spi, R> t : invoker.ext(point, biz).traces(method, call::apply, t -> false)) {
            if (!t.isDisabled() && outcome(point, spec, method, t) && t.getReturnValue() != null) {
                out.add(t.getReturnValue());
            }
        }
        return out;
    }

    /** REDUCE：按优先级依次加工 seed；跳过时保留上一步结果。 */
    public <E extends ExtensionPoint, T> T reduce(Class<E> point, BizContext biz, T seed, BiFunction<E, T, T> call) {
        ExtensionPointSpec spec = spec(point, ExecutionPolicy.REDUCE);
        Method method = method(point, call.getClass(), e -> call.apply(e, seed));
        // 每个实现拿到上一个成功实现的结果：成功后在调用线程上（breaker）更新，失败或超时的实现不改
        Object[] value = {seed};
        @SuppressWarnings("unchecked")
        List<Trace<Spi, T>> traces = invoker.ext(point, biz).traces(method, e -> call.apply(e, (T) value[0]), t -> {
            value[0] = t.getReturnValue();
            return false;
        });
        for (Trace<Spi, T> t : traces) {
            if (!t.isDisabled()) {
                outcome(point, spec, method, t);
            }
        }
        @SuppressWarnings("unchecked")
        T result = (T) value[0];
        return result;
    }

    /** 守护测试用：全部平台实现引用的定义 code。 */
    public List<String> referencedCodes() {
        return platform.points().values().stream()
                .flatMap(m -> m.entries().stream())
                .flatMap(e -> e.match().referencedCodes().stream())
                .distinct()
                .sorted()
                .toList();
    }

    /** 已挂载的场景包。 */
    public ScenePackages scenes() {
        return scenes;
    }

    /** 守护测试用：已注册平台实现的扩展点。 */
    public List<Class<?>> registeredPoints() {
        return List.copyOf(platform.points().keySet());
    }

    private ExtensionPointSpec spec(Class<?> point, ExecutionPolicy expected) {
        ExtensionPointSpec spec = PlatformDefaultPackage.spec(point);
        if (spec.policy() != expected) {
            throw new IllegalStateException(point.getSimpleName() + " is " + spec.policy() + ", called as " + expected);
        }
        registerTimeouts(point, spec);
        return spec;
    }

    /** 扩展点每个方法的超时登记到调用器（第一次用到时）。 */
    private void registerTimeouts(Class<?> point, ExtensionPointSpec spec) {
        if (registeredTimeouts.putIfAbsent(point, Boolean.TRUE) != null) {
            return;
        }
        for (Method m : point.getMethods()) {
            if (Modifier.isAbstract(m.getModifiers())) {
                invoker.extensionTimeout(operation(point, m), spec.timeoutMs(), spec.inTransaction());
            }
        }
    }

    /**
     * 本次调用的扩展点方法：扩展点只有一个抽象方法时就是它；否则用代理执行一次调用方的回调探测（按回调类缓存，回调须是调用处直接写的
     * lambda，除了调用一次扩展点方法不要有副作用）。
     */
    private static <E> Method method(Class<E> point, Class<?> callbackClass, Consumer<E> probe) {
        Method[] abstracts = Arrays.stream(point.getMethods())
                .filter(m -> Modifier.isAbstract(m.getModifiers()))
                .toArray(Method[]::new);
        if (abstracts.length == 1) {
            return abstracts[0];
        }
        Map<Class<?>, Method> known = PROBED.get(callbackClass);
        Method cached = known.get(point);
        if (cached != null) {
            return cached;
        }
        Method[] seen = new Method[1];
        Object proxy = Proxy.newProxyInstance(point.getClassLoader(), new Class<?>[] {point}, (p, m, args) -> {
            if (m.getDeclaringClass() != Object.class) {
                seen[0] = m;
            }
            return defaultValue(m.getReturnType());
        });
        try {
            probe.accept(point.cast(proxy));
        } catch (RuntimeException ignored) {
            // 探测时回调访问代理返回值（null）引起的异常可以忽略，记下调用的方法即可
        }
        if (seen[0] == null) {
            throw new IllegalArgumentException("callback does not call any method of " + point.getName());
        }
        known.put(point, seen[0]);
        return seen[0];
    }

    /** 一个实现的结果：成功为 true；失败时按失败策略抛出（拒绝）或记日志后返回 false（跳过）。两种都记原指标。 */
    private boolean outcome(Class<?> point, ExtensionPointSpec spec, Method method, Trace<?, ?> t) {
        String runner = t.getExt() == null ? "" : String.valueOf(t.getExt());
        PlatformDefaultPackage.Entry entry = platform.entryOf(runner);
        if (entry == null) {
            entry = scenes.entryOf(runner);
        }
        if (t.isSuccess()) {
            record(point, spec, entry, t, "hit");
            return true;
        }
        record(point, spec, entry, t, "error");
        Throwable error = t.getThrowable();
        if (spec.onFailure() == FailureMode.REJECT) {
            throw SpiExceptions.forExtension(error, operation(point, method));
        }
        log.warn(
                "extension skipped: point={} impl={} match={} error={}",
                point.getSimpleName(),
                entry == null ? t.getExt() : entry.implClass().getSimpleName(),
                entry == null ? "" : entry.match(),
                describe(error));
        return false;
    }

    private static String describe(Throwable error) {
        Throwable e = error;
        if (e instanceof InvocationException ie) {
            if (ie.kind() != InvocationException.Kind.FAILED || ie.getCause() == null) {
                return ie.kind().name().toLowerCase(java.util.Locale.ROOT);
            }
            e = ie.getCause();
        }
        return e instanceof BizException biz ? biz.code() : e.getClass().getSimpleName();
    }

    private void record(
            Class<?> point, ExtensionPointSpec spec, PlatformDefaultPackage.Entry e, Trace<?, ?> t, String outcome) {
        long millis = t.getDuration();
        boolean slow = millis > spec.timeoutMs();
        if (slow) {
            log.warn(
                    "extension over budget: point={} impl={} millis={}",
                    point.getSimpleName(),
                    e == null ? t.getExt() : e.implClass().getSimpleName(),
                    millis);
        }
        if (meters == null || e == null) {
            return;
        }
        String[] tags = {
            "point",
            point.getSimpleName(),
            "impl",
            e.implClass().getSimpleName(),
            "match",
            e.match().toString()
        };
        meters.counter(CALLS, withOutcome(tags, outcome)).increment();
        if (slow) {
            meters.counter(CALLS, withOutcome(tags, "slow")).increment();
        }
        meters.timer(DURATION, tags).record(Duration.ofMillis(millis));
    }

    private static String operation(Class<?> point, Method m) {
        return point.getName() + "#" + m.getName();
    }

    private static String[] withOutcome(String[] tags, String outcome) {
        String[] out = Arrays.copyOf(tags, tags.length + 2);
        out[tags.length] = "outcome";
        out[tags.length + 1] = outcome;
        return out;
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
