package com.yuanyuan.spi.runtime.guard;

import com.yuanyuan.bmf.core.BmfOptions;
import com.yuanyuan.bmf.core.InvocationException;
import com.yuanyuan.bmf.core.InvocationTarget;
import com.yuanyuan.bmf.core.impl.DefaultInvocationGuard;
import com.yuanyuan.common.resilience.ChannelCircuitBreaker;
import com.yuanyuan.spi.SpiException;
import com.yuanyuan.spi.runtime.SpiBizInstance;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.function.Function;
import java.util.function.Supplier;
import org.slf4j.MDC;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.util.MultiValueMap;

/**
 * 运行时的调用防护（SPI 规范页「第二层：故障隔离」，平台 SPI 计划 R1 步骤 5、W5-2）：在 bmf 的 {@link DefaultInvocationGuard}
 * （超时、每包并发上限、异常边界）之上加三件事：
 *
 * <ul>
 *   <li><b>熔断</b>：提供方操作声明了 {@code @SpiOperation(breaker = true)} 时经 {@link ChannelCircuitBreaker}（名字见 {@link SpiBizInstance#breakerName()}）。
 *       打开时不调用实现，抛 {@link InvocationException.Kind#REJECTED}（运行时翻译成 {@link SpiException#notSent}）。计入失败率的只有
 *       超时、实现抛出的未知错误与 {@code RETRYABLE} / {@code UNKNOWN_OUTCOME} / {@code RATE_LIMITED} / {@code AUTH_FAILED}；
 *       并发上限的拒绝与业务拒绝不计。熔断按名字缓存（Micrometer 同名 Gauge 只认第一次注册的对象），用到时才创建。
 *   <li><b>线程上下文类加载器</b>：调用期间一律切到业务包的加载器、结束恢复（bmf 只在超时路径切换）。
 *   <li><b>MDC</b>：超时路径在虚拟线程上执行，调用线程的 MDC 不可见；这里把调用方的 MDC 带过去，并加上 {@code bizCode}、{@code spiPlugin}。
 * </ul>
 *
 * 业务扩展点声明了 {@code inTransaction = true}（平台 SPI 计划 R3）时按 {@link #callerThread(String, long)} 登记：实现在调用线程上执行（看得到调用方的事务与线程变量），
 * 返回后耗时超过声明的超时即抛 {@link InvocationException.Kind#TIMEOUT}（结果作废，按扩展点的失败策略处理）；事务内不能中断，所以不换线程。
 *
 * <p>超时、并发上限、异常转换的开关就是 bmf 的同名键，读本实例自己的 {@link BmfOptions}（与调用器 builder 的参数分开持有，
 * 所以按操作登记超时只改这里，见 {@link #timeout(String, long)}）。
 */
public class ShopInvocationGuard extends DefaultInvocationGuard {

    public static final String MDC_BIZ_CODE = "bizCode";
    public static final String MDC_PLUGIN = "spiPlugin";

    private final BmfOptions options;
    private final Function<String, ChannelCircuitBreaker> breakerFactory;
    private final ConcurrentMap<String, ChannelCircuitBreaker> breakers = new ConcurrentHashMap<>();
    /** 在调用线程上执行的业务扩展操作 → 超时（毫秒）。 */
    private final ConcurrentMap<String, Long> callerThread = new ConcurrentHashMap<>();

    /**
     * @param options 本防护的开关（{@code invocationTimeoutMillis}、{@code maxConcurrentPerPlugin}、{@code wrapInvocationErrors}）
     * @param breakerFactory 按熔断名新建熔断器；拒绝时须抛 {@link #breakerOpen()} 给出的异常
     */
    public ShopInvocationGuard(BmfOptions options, Function<String, ChannelCircuitBreaker> breakerFactory) {
        super(options);
        this.options = options;
        this.breakerFactory = breakerFactory;
    }

    /** 熔断打开时抛的内部异常（不离开本类）。 */
    public static Supplier<RuntimeException> breakerOpen() {
        return BreakerOpen::new;
    }

    /** 计入熔断失败率的异常（见类注释）。 */
    public static boolean outage(Throwable error) {
        if (error instanceof InvocationException ie) {
            return switch (ie.kind()) {
                case TIMEOUT -> true;
                case REJECTED -> false;
                case FAILED -> ie.getCause() instanceof SpiException se ? outage(se.kind()) : true;
            };
        }
        if (error instanceof SpiException se) {
            return outage(se.kind());
        }
        return true;
    }

    private static boolean outage(SpiException.Kind kind) {
        return switch (kind) {
            case RETRYABLE, UNKNOWN_OUTCOME, RATE_LIMITED, AUTH_FAILED -> true;
            default -> false;
        };
    }

    @Override
    public <O> O invoke(InvocationTarget target, Supplier<O> call) {
        Supplier<O> scoped = withCallerContext(target, call);
        String breakerName = target.bizInstance() instanceof SpiBizInstance s ? s.breakerName() : null;
        Long deadline = callerThread.get(target.extensionCode());
        if (deadline != null && breakerName == null) {
            long start = System.nanoTime();
            O result = super.invoke(target, scoped);
            long millis = (System.nanoTime() - start) / 1_000_000;
            if (millis > deadline) {
                throw new InvocationException(
                        InvocationException.Kind.TIMEOUT,
                        target,
                        "took " + millis + "ms on the caller thread, over " + deadline + "ms",
                        null);
            }
            return result;
        }
        if (breakerName == null) {
            return super.invoke(target, scoped);
        }
        ChannelCircuitBreaker breaker = breakers.computeIfAbsent(breakerName, breakerFactory);
        try {
            return breaker.call(() -> super.invoke(target, scoped));
        } catch (BreakerOpen open) {
            throw new InvocationException(
                    InvocationException.Kind.REJECTED, target, "circuit breaker " + breakerName + " is open", null);
        }
    }

    /** 熔断是否放行新请求（只读）；还没创建的熔断视为放行。 */
    public boolean accepting(String breakerName) {
        ChannelCircuitBreaker breaker = breakers.get(breakerName);
        return breaker == null || breaker.accepting();
    }

    /**
     * 提前创建熔断（平台 SPI 计划 M5）：启动时就注册 {@code shop.channel.breaker.state} 等指标，看板与告警从一开始有数据，不必等第一次调用。
     * 已存在时不变。
     */
    public void register(String breakerName) {
        breakers.computeIfAbsent(breakerName, breakerFactory);
    }

    /** 已创建的熔断（只读查询用）。 */
    public Optional<ChannelCircuitBreaker> breaker(String breakerName) {
        return Optional.ofNullable(breakers.get(breakerName));
    }

    /** 当前对某个扩展点 code 生效的超时（毫秒）。 */
    public long timeoutOf(String extensionCode) {
        return options.invocationTimeoutMillis(extensionCode);
    }

    /** 登记某个操作的超时（{@code invocationTimeoutMillis.<code>}，在独立线程上执行、超时即中断）；已是该值时不改。 */
    public synchronized void timeout(String extensionCode, long millis) {
        if (millis <= 0) {
            throw new IllegalArgumentException("timeout must be positive: " + extensionCode);
        }
        callerThread.remove(extensionCode);
        setTimeoutOption(extensionCode, String.valueOf(millis));
    }

    /**
     * 登记某个业务扩展操作在调用线程上执行（扩展点 {@code inTransaction = true}）：bmf 的超时关掉（{@code invocationTimeoutMillis.<code>=0}，
     * 不换线程），返回后耗时超过 {@code millis} 即按超时失败。
     */
    public synchronized void callerThread(String extensionCode, long millis) {
        if (millis <= 0) {
            throw new IllegalArgumentException("timeout must be positive: " + extensionCode);
        }
        callerThread.put(extensionCode, millis);
        setTimeoutOption(extensionCode, "0");
    }

    /** 某个操作是否在调用线程上执行（只读，测试与诊断用）。 */
    public boolean runsOnCallerThread(String extensionCode) {
        return callerThread.containsKey(extensionCode);
    }

    private void setTimeoutOption(String extensionCode, String value) {
        String key = "invocationTimeoutMillis." + extensionCode;
        if (value.equals(options.get(key))) {
            return;
        }
        MultiValueMap<String, String> next = new LinkedMultiValueMap<>();
        options.parameters().forEach((k, v) -> next.put(k, v == null ? null : new java.util.ArrayList<>(v)));
        next.set(key, value);
        options.update(next);
    }

    private static <O> Supplier<O> withCallerContext(InvocationTarget target, Supplier<O> call) {
        Map<String, String> callerMdc = MDC.getCopyOfContextMap();
        String bizCode = target.bizInstance() == null || target.bizInstance().getBizInstanceId() == null
                ? null
                : target.bizInstance().getBizInstanceId().getBizCode();
        ClassLoader loader = target.classLoader();
        String plugin = target.pluginName();
        return () -> {
            Thread thread = Thread.currentThread();
            ClassLoader previousLoader = thread.getContextClassLoader();
            Map<String, String> previousMdc = MDC.getCopyOfContextMap();
            if (loader != null) {
                thread.setContextClassLoader(loader);
            }
            if (callerMdc != null) {
                MDC.setContextMap(callerMdc);
            }
            if (bizCode != null) {
                MDC.put(MDC_BIZ_CODE, bizCode);
            }
            MDC.put(MDC_PLUGIN, plugin);
            try {
                return call.get();
            } finally {
                thread.setContextClassLoader(previousLoader);
                if (previousMdc == null) {
                    MDC.clear();
                } else {
                    MDC.setContextMap(previousMdc);
                }
            }
        };
    }

    /** 熔断打开（ChannelCircuitBreaker 的 rejected）；不填栈。 */
    static final class BreakerOpen extends RuntimeException {
        BreakerOpen() {
            super("circuit breaker open", null, false, false);
        }
    }
}
