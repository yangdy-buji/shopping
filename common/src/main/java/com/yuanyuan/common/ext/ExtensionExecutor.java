package com.yuanyuan.common.ext;

import com.yuanyuan.common.BizException;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.BiFunction;
import java.util.function.Function;
import java.util.function.Supplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.aop.support.AopUtils;
import org.springframework.beans.factory.SmartInitializingSingleton;
import org.springframework.core.annotation.AnnotationUtils;

/**
 * 扩展点执行器（专题“模型扩展与打标”§9.2、§9.5）：按 {@link TagContext} 选出匹配实现，按扩展点声明的策略执行，无匹配时调用方走默认逻辑。
 *
 * <p>启动校验（单例就绪后，失败即启动失败）：实现必须带 {@link Extension} 且实现了声明的扩展点、扩展点带 {@link ExtensionPointSpec}、
 * 表达式合法、同一扩展点上 match + priority 不重复、FIRST_MATCH 最多一个默认实现。
 *
 * <p>与设计的差异（变更 iteration-5 #500）：
 * <ul>
 *   <li>“引用未注册的 code 启动失败”改由守护测试核对：启动时查 ext_definition 会让不开 Flyway 的测试上下文起不来，线上也不该因一条定义被退役而起不来。
 *   <li>同步扩展点 100 毫秒预算只计时：换线程执行会丢事务与 MDC，超预算记 outcome = slow，不中断。
 *   <li>调用方不传策略，策略声明在扩展点上（{@link ExtensionPointSpec}），这里按方法校验。
 * </ul>
 */
public final class ExtensionExecutor implements SmartInitializingSingleton {

    private static final Logger log = LoggerFactory.getLogger(ExtensionExecutor.class);
    private static final String CALLS = "shop.extension.calls";
    private static final String DURATION = "shop.extension.duration";
    static final Duration BUDGET = Duration.ofMillis(100);

    private record Entry(ExtensionPoint impl, Class<?> implClass, ExtensionMatch match, int priority) {}

    private record PointMeta(FailureMode onFailure, List<Entry> entries) {}

    private final Supplier<? extends Collection<? extends ExtensionPoint>> source;
    private final MeterRegistry meters;
    private volatile Map<Class<?>, PointMeta> points;

    /** 实现是普通 Bean：单例就绪后才收集，实现依赖业务 Bean、业务 Bean 依赖执行器不构成循环。 */
    ExtensionExecutor(Supplier<? extends Collection<? extends ExtensionPoint>> source, MeterRegistry meters) {
        this.source = source;
        this.meters = meters;
    }

    /** Spring 装配：单例就绪后才收集实现并校验（{@link #afterSingletonsInstantiated}）。 */
    public static ExtensionExecutor deferred(
            Supplier<? extends Collection<? extends ExtensionPoint>> source, MeterRegistry meters) {
        return new ExtensionExecutor(source, meters);
    }

    /** 单测与静态工具：立即校验。 */
    public static ExtensionExecutor of(Collection<? extends ExtensionPoint> impls) {
        ExtensionExecutor e = new ExtensionExecutor(() -> impls, null);
        e.afterSingletonsInstantiated();
        return e;
    }

    public static ExtensionExecutor of(ExtensionPoint... impls) {
        return of(List.of(impls));
    }

    @Override
    public void afterSingletonsInstantiated() {
        points();
    }

    private Map<Class<?>, PointMeta> points() {
        Map<Class<?>, PointMeta> p = points;
        if (p == null) {
            synchronized (this) {
                if (points == null) {
                    points = build(source.get());
                }
                p = points;
            }
        }
        return p;
    }

    private static Map<Class<?>, PointMeta> build(Collection<? extends ExtensionPoint> impls) {
        Map<Class<?>, List<Entry>> grouped = new HashMap<>();
        for (ExtensionPoint impl : impls) {
            Class<?> type = AopUtils.getTargetClass(impl);
            Extension ext = AnnotationUtils.findAnnotation(type, Extension.class);
            if (ext == null) {
                throw new IllegalStateException("extension point implementation without @Extension: " + type.getName());
            }
            Class<? extends ExtensionPoint> point = ext.point();
            if (!point.isInstance(impl)) {
                throw new IllegalStateException(type.getName() + " does not implement " + point.getName());
            }
            grouped.computeIfAbsent(point, k -> new ArrayList<>())
                    .add(new Entry(impl, type, ExtensionMatch.parse(ext.match()), ext.priority()));
        }
        Map<Class<?>, PointMeta> out = new HashMap<>();
        grouped.forEach((point, entries) -> {
            ExtensionPointSpec spec = spec(point);
            validate(point, spec, entries);
            entries.sort(Comparator.comparingInt(Entry::priority)
                    .thenComparing(e -> e.match().sellerScoped())
                    .thenComparing(e -> e.implClass().getName()));
            out.put(point, new PointMeta(spec.onFailure(), List.copyOf(entries)));
        });
        return Map.copyOf(out);
    }

    private static ExtensionPointSpec spec(Class<?> point) {
        ExtensionPointSpec spec = point.getAnnotation(ExtensionPointSpec.class);
        if (spec == null || !point.isInterface()) {
            throw new IllegalStateException(
                    "extension point must be an interface with @ExtensionPointSpec: " + point.getName());
        }
        return spec;
    }

    private static void validate(Class<?> point, ExtensionPointSpec spec, List<Entry> entries) {
        Map<String, Class<?>> seen = new HashMap<>();
        long defaults = 0;
        for (Entry e : entries) {
            Class<?> other = seen.putIfAbsent(e.match() + "#" + e.priority(), e.implClass());
            if (other != null) {
                throw new IllegalStateException("duplicate extension on " + point.getSimpleName() + " (" + e.match()
                        + ", priority " + e.priority() + "): " + other.getName() + ", "
                        + e.implClass().getName());
            }
            defaults += e.match().isDefault() ? 1 : 0;
        }
        if (spec.policy() == ExecutionPolicy.FIRST_MATCH && defaults > 1) {
            throw new IllegalStateException("more than one default extension on " + point.getSimpleName());
        }
    }

    /** FIRST_MATCH：第一个命中实现的结果；没有命中（或 SKIP 降级）为空，调用方走默认逻辑。 */
    public <E extends ExtensionPoint, R> Optional<R> first(Class<E> point, TagContext ctx, Function<E, R> call) {
        PointMeta meta = meta(point, ExecutionPolicy.FIRST_MATCH);
        for (Entry e : meta.entries()) {
            if (e.match().matches(ctx)) {
                return Optional.ofNullable(invoke(point, meta, e, call, null));
            }
        }
        return Optional.empty();
    }

    /** ALL：全部命中实现依次执行，返回非空结果（校验类约定：有结果即拒绝，由调用方判定）。 */
    public <E extends ExtensionPoint, R> List<R> all(Class<E> point, TagContext ctx, Function<E, R> call) {
        PointMeta meta = meta(point, ExecutionPolicy.ALL);
        List<R> out = new ArrayList<>();
        for (Entry e : meta.entries()) {
            if (e.match().matches(ctx)) {
                R r = invoke(point, meta, e, call, null);
                if (r != null) {
                    out.add(r);
                }
            }
        }
        return out;
    }

    /** REDUCE：按优先级依次加工 seed；SKIP 降级时保留上一步结果。 */
    public <E extends ExtensionPoint, T> T reduce(Class<E> point, TagContext ctx, T seed, BiFunction<E, T, T> call) {
        PointMeta meta = meta(point, ExecutionPolicy.REDUCE);
        T value = seed;
        for (Entry e : meta.entries()) {
            if (e.match().matches(ctx)) {
                T current = value;
                value = invoke(point, meta, e, impl -> call.apply(impl, current), current);
            }
        }
        return value;
    }

    /** 守护测试用：全部实现引用的定义 code。 */
    public List<String> referencedCodes() {
        return points().values().stream()
                .flatMap(m -> m.entries().stream())
                .flatMap(e -> e.match().referencedCodes().stream())
                .distinct()
                .sorted()
                .toList();
    }

    /** 守护测试用：已注册实现的扩展点。 */
    public List<Class<?>> registeredPoints() {
        return List.copyOf(points().keySet());
    }

    private PointMeta meta(Class<?> point, ExecutionPolicy expected) {
        ExtensionPointSpec spec = spec(point);
        if (spec.policy() != expected) {
            throw new IllegalStateException(point.getSimpleName() + " is " + spec.policy() + ", called as " + expected);
        }
        PointMeta meta = points().get(point);
        return meta == null ? new PointMeta(spec.onFailure(), List.of()) : meta;
    }

    @SuppressWarnings("unchecked")
    private <E extends ExtensionPoint, R> R invoke(
            Class<E> point, PointMeta meta, Entry e, Function<E, R> call, R onSkip) {
        long start = System.nanoTime();
        try {
            R r = call.apply((E) e.impl());
            record(point, e, System.nanoTime() - start, "hit");
            return r;
        } catch (RuntimeException ex) {
            record(point, e, System.nanoTime() - start, "error");
            if (meta.onFailure() == FailureMode.REJECT) {
                throw ex;
            }
            log.warn(
                    "extension skipped: point={} impl={} match={} error={}",
                    point.getSimpleName(),
                    e.implClass().getSimpleName(),
                    e.match(),
                    ex instanceof BizException biz ? biz.code() : ex.getClass().getSimpleName());
            return onSkip;
        }
    }

    private void record(Class<?> point, Entry e, long nanos, String outcome) {
        boolean slow = nanos > BUDGET.toNanos();
        if (slow) {
            log.warn(
                    "extension over budget: point={} impl={} millis={}",
                    point.getSimpleName(),
                    e.implClass().getSimpleName(),
                    nanos / 1_000_000);
        }
        if (meters == null) {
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
        meters.timer(DURATION, tags).record(Duration.ofNanos(nanos));
    }

    private static String[] withOutcome(String[] tags, String outcome) {
        String[] out = Arrays.copyOf(tags, tags.length + 2);
        out[tags.length] = "outcome";
        out[tags.length + 1] = outcome;
        return out;
    }
}
