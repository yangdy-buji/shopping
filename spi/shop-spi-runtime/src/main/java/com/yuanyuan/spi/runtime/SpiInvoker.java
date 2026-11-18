package com.yuanyuan.spi.runtime;

import com.yuanyuan.bmf.BmfInvoker;
import com.yuanyuan.bmf.ExtensionInvoker;
import com.yuanyuan.bmf.config.BizConfigRegistry;
import com.yuanyuan.bmf.core.BmfOptions;
import com.yuanyuan.bmf.core.InvocationTarget;
import com.yuanyuan.bmf.core.impl.DefaultBusinessPluginSelector;
import com.yuanyuan.bmf.plugin.BusinessPlugin;
import com.yuanyuan.bmf.plugin.EnvEnum;
import com.yuanyuan.spi.BizContext;
import com.yuanyuan.spi.CallBudget;
import com.yuanyuan.spi.CallContext;
import com.yuanyuan.spi.CapabilityProvider;
import com.yuanyuan.spi.Deadline;
import com.yuanyuan.spi.SpiContract;
import com.yuanyuan.spi.SpiException;
import com.yuanyuan.spi.SpiOperation;
import com.yuanyuan.spi.runtime.config.SpiConnections;
import com.yuanyuan.spi.runtime.credential.CredentialRefs;
import com.yuanyuan.spi.runtime.credential.InMemoryTokenCache;
import com.yuanyuan.spi.runtime.credential.RefCredentialAccessor;
import com.yuanyuan.spi.runtime.guard.ShopInvocationGuard;
import com.yuanyuan.spi.runtime.observe.RecentCalls;
import com.yuanyuan.spi.runtime.observe.SpiMetrics;
import com.yuanyuan.spi.runtime.plugin.PackageStatus;
import com.yuanyuan.spi.runtime.plugin.ProviderEntry;
import com.yuanyuan.spi.runtime.plugin.SpiPackages;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.ParameterizedType;
import java.lang.reflect.Proxy;
import java.lang.reflect.Type;
import java.time.Clock;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.BiFunction;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * 平台代码使用商业能力 SPI 的唯一入口（SPI 规范页「SPI 调用规范」，平台 SPI 计划 R1）：
 *
 * <ul>
 *   <li>{@link #provider(Class, BizContext)}：能力提供方。按业务身份上的绑定（{@code shop.biz.identities.<身份>.capabilities.<能力>.providers}，
 *       沿身份树继承）或单据上记录的 code 选包里的实现；连接、凭证、令牌缓存、合并后的参数放进 {@link CallContext}。
 *   <li>{@link #ext(Class, BizContext)}：业务扩展，经 bmf 调用器按业务身份链与场景选实现。
 *   <li>{@link #isAccepting}：熔断的只读状态（平台 SPI 计划 W5-2），调用方写本地「已提交」状态前看一眼。
 * </ul>
 * 业务身份必传：拿不到身份说明上游漏传，按缺陷处理，不默认成根身份。
 */
public final class SpiInvoker {

    private static final Logger log = LoggerFactory.getLogger(SpiInvoker.class);

    private final SpiPackages packages;
    private final BizConfigRegistry config;
    private final SpiConnections connections;
    private final CredentialRefs credentialRefs;
    private final InMemoryTokenCache tokens;
    private final ShopInvocationGuard guard;
    private final ExtensionInvoker extensions;
    private final SpiMetrics metrics;
    private final SpiRuntimeProperties properties;
    private final Clock clock;
    private final Map<String, Long> registeredTimeouts = new ConcurrentHashMap<>();

    public SpiInvoker(
            SpiPackages packages,
            BizConfigRegistry config,
            SpiConnections connections,
            CredentialRefs credentialRefs,
            InMemoryTokenCache tokens,
            ShopInvocationGuard guard,
            ExtensionInvoker extensions,
            SpiMetrics metrics,
            SpiRuntimeProperties properties,
            Clock clock) {
        this.packages = packages;
        this.config = config;
        this.connections = connections;
        this.credentialRefs = credentialRefs;
        this.tokens = tokens;
        this.guard = guard;
        this.extensions = extensions;
        this.metrics = metrics;
        this.properties = properties;
        this.clock = clock;
    }

    /**
     * 只跑业务扩展的调用器（平台 SPI 计划 R3）：给不起 Spring 容器的地方用（{@code ExtensionExecutor.of} 的单测与纯函数入口），业务包来源只有
     * 传入的平台业务包，参数与 Spring 装配的缺省值相同（{@link SpiRuntimeProperties} 缺省）。提供方调用不可用。
     */
    public static SpiInvoker forExtensions(List<BusinessPlugin> platformPlugins) {
        SpiRuntimeProperties properties = new SpiRuntimeProperties();
        Map<String, String> params = SpiRuntimeConfiguration.invokerParameters(properties);
        ShopInvocationGuard guard = new ShopInvocationGuard(BmfOptions.of(params), name -> {
            throw new IllegalStateException("business extensions do not use circuit breakers: " + name);
        });
        platformPlugins.forEach(p -> p.initialize(EnvEnum.UNKNOWN, BmfInvoker.getParameters()));
        SpiMetrics metrics = new SpiMetrics(null, name -> name);
        ExtensionInvoker extensions = ExtensionInvoker.builder()
                .parameters(SpiRuntimeConfiguration.extensionInvokerParameters(params))
                .selector(new DefaultBusinessPluginSelector(platformPlugins))
                .invocationGuard(guard)
                .listener(metrics)
                .build();
        return new SpiInvoker(null, null, null, null, null, guard, extensions, metrics, properties, Clock.systemUTC());
    }

    /**
     * 登记一个业务扩展操作的超时（{@code ExtensionExecutor} 按扩展点的 {@code @ExtensionPointSpec} 登记）：配置
     * {@code shop.spi.timeout-ms."[接口全名#方法名]"} 优先，其次声明的 {@code timeoutMs}，都没有用 {@code shop.spi.extension-timeout-ms}。
     *
     * @param callerThread 扩展点允许在事务内调用：在调用线程上执行，返回后判定超时
     */
    public void extensionTimeout(String operation, long declaredMillis, boolean callerThread) {
        Long configured = properties.getTimeoutMs().get(operation);
        long millis = configured != null && configured > 0
                ? configured
                : declaredMillis > 0 ? declaredMillis : properties.getExtensionTimeoutMs();
        if (callerThread) {
            guard.callerThread(operation, millis);
        } else {
            guard.timeout(operation, millis);
        }
    }

    /** 能力提供方调用；{@code contract} 须带 {@link SpiContract}。 */
    public <P extends CapabilityProvider> ProviderCall<P> provider(Class<P> contract, BizContext biz) {
        requireProviders();
        Objects.requireNonNull(biz, "biz identity is required for every SPI call");
        capabilityOf(contract);
        return new ProviderCall<>(this, contract, biz, null, null);
    }

    /** 业务扩展调用；{@code point} 是扩展点接口。 */
    public <E> ExtCall<E> ext(Class<E> point, BizContext biz) {
        Objects.requireNonNull(biz, "biz identity is required for every SPI call");
        if (!point.isInterface()) {
            throw new IllegalArgumentException("extension point must be an interface: " + point.getName());
        }
        return new ExtCall<>(extensions, point, SpiBizInstance.of(biz));
    }

    /** 某提供方（某连接，{@code null} 为默认连接）的默认熔断是否放行新请求；提供方不可用时为 false。 */
    public boolean isAccepting(Class<? extends CapabilityProvider> contract, String code, String connectionId) {
        return isAccepting(contract, code, connectionId, "");
    }

    /** 同上，指定熔断分组（{@code @SpiOperation#breakerGroup}）。 */
    public boolean isAccepting(
            Class<? extends CapabilityProvider> contract, String code, String connectionId, String breakerGroup) {
        requireProviders();
        if (packages.catalog().find(contract, code).isEmpty()) {
            return false;
        }
        String capability = capabilityOf(contract);
        String id = connectionId == null ? connections.defaultConnectionId(capability, code) : connectionId;
        boolean isDefault = id.equals(connections.defaultConnectionId(capability, code));
        return guard.accepting(breakerName(code, breakerGroup, id, isDefault));
    }

    /**
     * 提前创建某提供方（某连接，{@code null} 为默认连接）的熔断，让指标在启动时就注册（平台 SPI 计划 M5：支付迁移后旧实现的熔断改名为
     * {@code <渠道>-legacy}，新路径的 {@code stripe} / {@code paypal} 熔断若等第一次调用才建，启动后看板与告警没有数据）。只建名字，不要求包已加载。
     */
    public void registerBreaker(
            Class<? extends CapabilityProvider> contract, String code, String connectionId, String breakerGroup) {
        requireProviders();
        String capability = capabilityOf(contract);
        String id = connectionId == null ? connections.defaultConnectionId(capability, code) : connectionId;
        boolean isDefault = id.equals(connections.defaultConnectionId(capability, code));
        guard.register(breakerName(code, breakerGroup, id, isDefault));
    }

    /** 已加载包的状态（只跑业务扩展的调用器没有包，为空）。 */
    public List<PackageStatus> packages() {
        return packages == null ? List.of() : packages.statuses();
    }

    private void requireProviders() {
        if (packages == null) {
            throw new IllegalStateException("this SPI invoker only runs business extensions");
        }
    }

    /** 本实例近一小时按包的调用量、失败数与最近一次失败（管理后台 R6，变更 platform-spi #273）。 */
    public RecentCalls.Stats recentCalls(String packageCode) {
        return metrics.recent().of(packageCode);
    }

    /**
     * 某业务身份合并后的配置，逐项标出取自哪个身份（管理后台 R6 只读展示，变更 platform-spi #274）。合并规则同运行时：从根到当前身份逐层覆盖，
     * Map 按键合并，列表与标量整体替换，值为 null 去掉继承来的项。
     */
    public List<EffectiveConfig.Entry> effectiveConfig(String identity) {
        return EffectiveConfig.explain(config.current(), identity);
    }

    /** 配置里声明了配置的身份（不含只在注册表里登记、没有任何配置的身份）。 */
    public java.util.Set<String> configuredIdentities() {
        return config.current().identities();
    }

    static String capabilityOf(Class<?> contract) {
        SpiContract spec = contract.getAnnotation(SpiContract.class);
        if (spec == null) {
            throw new IllegalArgumentException(contract.getName() + " is not annotated with @SpiContract");
        }
        return spec.capability();
    }

    /** 熔断名：{@code <code>[-<分组>][@<非默认连接>]}（平台 SPI 计划波次 5「熔断与指标连续」）。 */
    static String breakerName(String code, String group, String connectionId, boolean defaultConnection) {
        return code
                + (group == null || group.isBlank() ? "" : "-" + group)
                + (defaultConnection ? "" : "@" + connectionId);
    }

    /**
     * 绑定的提供方 code（按绑定顺序）。沿身份链取第一个「至少有一个提供方可用」的绑定，并去掉其中不可用的（包被停用或加载失败）：
     * 子身份绑定的包被停用后，调用改走父身份上的绑定（平台 SPI 计划 R6 验收，变更 platform-spi #271）。整条链上的绑定都不可用时
     * 返回最近的绑定原样（调用时按「提供方不可用」报 UNSUPPORTED）；单据定向的 {@code byCode} 不经这里，包停用时仍是 UNSUPPORTED。
     */
    List<String> boundCodes(Class<?> contract, BizContext biz) {
        String capability = capabilityOf(contract);
        Map<String, ProviderEntry> available = packages.catalog().of(contract);
        List<String> nearest = null;
        for (String identity : config.current().chain(biz.identity().code())) {
            List<String> codes = config.config(identity).getStringList("capabilities", capability, "providers");
            if (codes.isEmpty()) {
                // 这一级合并后没有绑定：要么以上都没有，要么这一级用 providers: null 去掉了继承来的绑定，都不再往上找
                break;
            }
            if (nearest == null) {
                nearest = codes;
            }
            List<String> usable = codes.stream().filter(available::containsKey).toList();
            if (!usable.isEmpty()) {
                return usable;
            }
        }
        return nearest == null ? List.of() : nearest;
    }

    String primaryCode(Class<?> contract, BizContext biz) {
        List<String> codes = boundCodes(contract, biz);
        if (codes.isEmpty()) {
            throw new SpiException(
                    SpiException.Kind.UNSUPPORTED,
                    "no provider bound for " + capabilityOf(contract) + " along the identity chain of "
                            + biz.identity().code());
        }
        return codes.getFirst();
    }

    <P extends CapabilityProvider, R> ProviderResult<R> invoke(
            Class<P> contract,
            BizContext biz,
            String code,
            String explicitConnection,
            BiFunction<P, CallContext, R> callback) {
        String capability = capabilityOf(contract);
        ProviderEntry entry = packages.catalog()
                .find(contract, code)
                .orElseThrow(() -> new SpiException(
                        SpiException.Kind.UNSUPPORTED, "provider " + code + " of " + capability + " is not available"));
        Map<String, Object> identitySettings =
                config.config(biz.identity().code()).getMap("capabilities", capability, "settings", code);
        String identityConnection = identitySettings.get("connection") instanceof String s ? s : null;
        SpiConnections.Resolved connection =
                connections.resolve(capability, code, explicitConnection, identityConnection);
        String connectionId = connection.ref().connectionId();
        CallContext ctx = new CallContext(
                biz,
                connection.ref(),
                new RefCredentialAccessor(
                        connectionId,
                        connection.settings().credentialRef(),
                        connection.settings().credentials(),
                        credentialRefs),
                tokens.scoped(code, connectionId),
                CallBudget.unlimited(),
                settings(connection.settings().settings(), identitySettings),
                new Deadline(clock.instant().plusMillis(properties.getProviderTimeoutMs())),
                clock);
        Operations ops = new Operations(contract, entry, biz, connectionId, connection.isDefault());
        P proxy = ops.proxy(contract, entry.instance());
        R value = callback.apply(proxy, ctx);
        return new ProviderResult<>(code, connectionId, value);
    }

    /** 连接级参数在下，业务身份上的参数覆盖；嵌套的键用点号连接，列表用逗号连接。 */
    static Map<String, String> settings(Map<String, String> connectionSettings, Map<String, Object> identitySettings) {
        Map<String, String> out = new LinkedHashMap<>(connectionSettings);
        flatten("", identitySettings, out);
        return out;
    }

    private static void flatten(String prefix, Map<?, ?> map, Map<String, String> out) {
        map.forEach((k, v) -> {
            String key = prefix + k;
            if (v instanceof Map<?, ?> nested) {
                flatten(key + ".", nested, out);
            } else if (v instanceof List<?> list) {
                out.put(key, list.stream().map(String::valueOf).collect(Collectors.joining(",")));
            } else if (v != null) {
                out.put(key, String.valueOf(v));
            }
        });
    }

    private long timeoutOf(String operation, SpiOperation spec) {
        Long configured = properties.getTimeoutMs().get(operation);
        long millis = configured != null && configured > 0
                ? configured
                : spec != null && spec.timeoutMs() > 0 ? spec.timeoutMs() : properties.getProviderTimeoutMs();
        Long known = registeredTimeouts.get(operation);
        if (known == null || known != millis) {
            guard.timeout(operation, millis);
            registeredTimeouts.put(operation, millis);
        }
        return millis;
    }

    /** 一次提供方调用里所有方法调用的处理：端口取值直接返回端口代理，其余方法经防护执行。 */
    private final class Operations {
        private final Class<?> contract;
        private final ProviderEntry entry;
        private final BizContext biz;
        private final String connectionId;
        private final boolean defaultConnection;

        Operations(
                Class<?> contract,
                ProviderEntry entry,
                BizContext biz,
                String connectionId,
                boolean defaultConnection) {
            this.contract = contract;
            this.entry = entry;
            this.biz = biz;
            this.connectionId = connectionId;
            this.defaultConnection = defaultConnection;
        }

        <T> T proxy(Class<T> type, Object target) {
            InvocationHandler handler = (proxy, method, args) -> handle(proxy, target, method, args);
            return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[] {type}, handler));
        }

        private Object handle(Object proxy, Object target, Method method, Object[] args) throws Throwable {
            if (method.getDeclaringClass() == Object.class) {
                return switch (method.getName()) {
                    case "equals" -> proxy == args[0];
                    case "hashCode" -> System.identityHashCode(proxy);
                    default -> "SpiProxy[" + contract.getSimpleName() + ":" + entry.code() + "@" + connectionId + "]";
                };
            }
            Optional<Class<?>> port = portType(method);
            if (port.isPresent()) {
                Object value = direct(target, method, args);
                if (value instanceof Optional<?> optional) {
                    return optional.map(v -> proxy(port.get(), v));
                }
                return value == null ? null : proxy(port.get(), value);
            }
            return operation(target, method, args);
        }

        private Object operation(Object target, Method method, Object[] args) {
            String operation = method.getDeclaringClass().getName() + "#" + method.getName();
            SpiOperation spec = method.getAnnotation(SpiOperation.class);
            timeoutOf(operation, spec);
            String breaker = spec != null && spec.breaker()
                    ? breakerName(entry.code(), spec.breakerGroup(), connectionId, defaultConnection)
                    : null;
            InvocationTarget invocation = new InvocationTarget(
                    entry.packageCode() + "@" + connectionId,
                    target.getClass().getName(),
                    operation,
                    SpiBizInstance.forOperation(biz, breaker),
                    entry.classLoader());
            long start = System.nanoTime();
            Throwable failure = null;
            try {
                return guard.invoke(invocation, () -> reflect(target, method, args));
            } catch (Throwable e) {
                failure = e;
                throw SpiExceptions.forProvider(e, operation);
            } finally {
                String outcome = SpiExceptions.outcome(failure);
                metrics.record(
                        contract.getSimpleName(),
                        entry.packageCode(),
                        biz.identity().code(),
                        outcome,
                        System.nanoTime() - start);
                if (failure != null) {
                    log.info(
                            "SPI call {} provider={} package={} connection={} biz={} outcome={}",
                            operation,
                            entry.code(),
                            entry.packageCode(),
                            connectionId,
                            biz.identity().code(),
                            outcome);
                }
            }
        }

        /** 端口取值：在包的类加载器下直接调用（不计时、不经熔断），异常同样翻译。 */
        private Object direct(Object target, Method method, Object[] args) {
            Thread thread = Thread.currentThread();
            ClassLoader previous = thread.getContextClassLoader();
            thread.setContextClassLoader(entry.classLoader());
            try {
                return reflect(target, method, args);
            } catch (Throwable e) {
                throw SpiExceptions.forProvider(e, method.getDeclaringClass().getName() + "#" + method.getName());
            } finally {
                thread.setContextClassLoader(previous);
            }
        }
    }

    /** 无参、返回契约包（{@code com.yuanyuan.spi.} 下，不含 shop-spi-base 本身）里的接口或其 Optional 的方法是端口取值。 */
    static Optional<Class<?>> portType(Method method) {
        if (method.getParameterCount() != 0 || method.isAnnotationPresent(SpiOperation.class)) {
            return Optional.empty();
        }
        Class<?> type = method.getReturnType();
        if (type == Optional.class) {
            Type generic = method.getGenericReturnType();
            if (generic instanceof ParameterizedType p && p.getActualTypeArguments()[0] instanceof Class<?> arg) {
                type = arg;
            } else {
                return Optional.empty();
            }
        }
        return type.isInterface() && isContractPackage(type) ? Optional.of(type) : Optional.empty();
    }

    private static boolean isContractPackage(Class<?> type) {
        String pkg = type.getPackageName();
        return pkg.startsWith("com.yuanyuan.spi.");
    }

    private static Object reflect(Object target, Method method, Object[] args) {
        try {
            return method.invoke(target, args);
        } catch (InvocationTargetException e) {
            throw sneaky(e.getCause());
        } catch (IllegalAccessException e) {
            throw new IllegalStateException("cannot call " + method, e);
        }
    }

    @SuppressWarnings("unchecked")
    private static <T extends Throwable> RuntimeException sneaky(Throwable e) throws T {
        throw (T) e;
    }
}
