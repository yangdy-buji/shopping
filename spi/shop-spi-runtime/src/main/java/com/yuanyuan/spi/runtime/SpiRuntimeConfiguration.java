package com.yuanyuan.spi.runtime;

import com.yuanyuan.bmf.BmfInvoker;
import com.yuanyuan.bmf.ExtensionInvoker;
import com.yuanyuan.bmf.config.BizConfigRegistry;
import com.yuanyuan.bmf.core.BmfOptions;
import com.yuanyuan.bmf.plugin.BusinessPlugin;
import com.yuanyuan.bmf.plugin.EnvEnum;
import com.yuanyuan.bmf.spec.BizCodeHierarchy;
import com.yuanyuan.common.resilience.ChannelCircuitBreaker;
import com.yuanyuan.spi.ext.ExtensionPoint;
import com.yuanyuan.spi.runtime.config.SpiConnections;
import com.yuanyuan.spi.runtime.config.SpringBizConfigSource;
import com.yuanyuan.spi.runtime.credential.CredentialRefs;
import com.yuanyuan.spi.runtime.credential.InMemoryTokenCache;
import com.yuanyuan.spi.runtime.ext.ExtensionExecutor;
import com.yuanyuan.spi.runtime.ext.PlatformDefaultPackage;
import com.yuanyuan.spi.runtime.ext.ScenePackages;
import com.yuanyuan.spi.runtime.ext.SceneSettings;
import com.yuanyuan.spi.runtime.guard.ShopInvocationGuard;
import com.yuanyuan.spi.runtime.observe.RecentCalls;
import com.yuanyuan.spi.runtime.observe.SpiMetrics;
import com.yuanyuan.spi.runtime.observe.SpiPluginsHealthIndicator;
import com.yuanyuan.spi.runtime.plugin.PackagesAndPlatformSelector;
import com.yuanyuan.spi.runtime.plugin.SpiPackageStates;
import com.yuanyuan.spi.runtime.plugin.SpiPackages;
import io.micrometer.core.instrument.MeterRegistry;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.util.MultiValueMap;

/**
 * 装配 SPI 运行时（平台 SPI 计划 R1）。bmf 开关按生效范围分两处（docs/handoff.md「R1 接入时要打开的 bmf 开关」）：
 *
 * <ul>
 *   <li><b>调用器实例参数</b>（{@link #invokerParameters}）：{@code bizCodeHierarchy=domain}、{@code scenarioFallback=true}、
 *       {@code invocationTimeoutMillis}、{@code maxConcurrentPerPlugin}、{@code wrapInvocationErrors=true}、{@code selectionCache}；
 *       调用防护 {@link ShopInvocationGuard} 用同一组参数自建 {@link BmfOptions}。
 *   <li><b>进程级参数</b>（{@link #applyProcessParameters}）：{@code bizCodeHierarchy=domain}（无参 {@code BizInstance.getParent()} 读它）、
 *       {@code pluginLoadIsolation=true}。插件管理不用进程级的 {@code bmf.plugin.manager.*}：这里直接按同样的含义构造
 *       （启用、目录、HTTP 关闭、自己优先、共享白名单），见 {@link SpiPackages}。
 *   <li><b>不配</b>：{@code scriptEnabled}（缺省关）、{@code useTransmittableThreadLocal}。
 * </ul>
 * 配置源用 {@code new BizConfigRegistry(source, () -> BizCodeHierarchy.DOMAIN)} 显式传继承方向。
 */
@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(SpiRuntimeProperties.class)
public class SpiRuntimeConfiguration {

    /** 进程级 bmf 参数（与已有参数合并）。 */
    static synchronized void applyProcessParameters() {
        MultiValueMap<String, String> merged = new LinkedMultiValueMap<>();
        MultiValueMap<String, String> current = BmfInvoker.getParameters();
        if (current != null) {
            current.forEach((k, v) -> merged.put(k, v == null ? null : new ArrayList<>(v)));
        }
        merged.set("bizCodeHierarchy", "domain");
        merged.set("pluginLoadIsolation", "true");
        BmfInvoker.setParameters(merged);
    }

    /** 调用器实例与调用防护共用的参数。 */
    static Map<String, String> invokerParameters(SpiRuntimeProperties p) {
        Map<String, String> params = new LinkedHashMap<>();
        params.put("bizCodeHierarchy", "domain");
        params.put("scenarioFallback", "true");
        params.put("invocationTimeoutMillis", String.valueOf(p.getExtensionTimeoutMs()));
        params.put("maxConcurrentPerPlugin", String.valueOf(p.getMaxConcurrentPerPlugin()));
        // 平台默认包是平台自己的代码（R3）：不设并发上限（上限是为了隔离包；平台扩展在调用线程上执行，嵌套调用也不占名额）
        params.put("maxConcurrentPerPlugin." + PlatformDefaultPackage.NAME, "0");
        params.put("wrapInvocationErrors", "true");
        params.put("selectionCache", String.valueOf(p.isSelectionCache()));
        p.getTimeoutMs().forEach((code, ms) -> {
            if (ms != null && ms > 0) {
                params.put("invocationTimeoutMillis." + code, String.valueOf(ms));
            }
        });
        return params;
    }

    /**
     * 业务扩展调用器（bmf 执行器）的参数：在共用参数上关掉选择结果缓存（平台 SPI 计划 R3）。bmf 的缓存键只有扩展点、业务身份与场景，而平台默认实现的
     * 匹配条件还看 {@code BizContext} 的属性（{@code attr:} 条件，属性值可能是买家自由文本，不能做成场景进缓存键与日志），缓存会把不同属性的请求
     * 当成同一个。不缓存时每次调用沿身份链重新筛选（业务包很少，每包按扩展点类型的筛选结果 bmf 仍有缓存）。{@code shop.spi.selection-cache} 因此
     * 对业务扩展不起作用。
     */
    static Map<String, String> extensionInvokerParameters(Map<String, String> shared) {
        Map<String, String> params = new LinkedHashMap<>(shared);
        params.put("selectionCache", "false");
        return params;
    }

    static void validate(SpiRuntimeProperties p) {
        if (p.getProviderTimeoutMs() <= 0 || p.getExtensionTimeoutMs() <= 0) {
            // 0 会关掉超时，连带关掉调用期间的线程与类加载器切换（SPI 规范页「第二层」要求每个调用都有超时）
            throw new IllegalArgumentException(
                    "shop.spi.provider-timeout-ms and extension-timeout-ms must be positive");
        }
        p.getTimeoutMs().forEach((code, ms) -> {
            if (ms == null || ms <= 0) {
                throw new IllegalArgumentException("shop.spi.timeout-ms[" + code + "] must be positive");
            }
        });
    }

    @Bean
    SpiPackages spiPackages(SpiRuntimeProperties properties, ObjectProvider<Clock> clock) {
        validate(properties);
        applyProcessParameters();
        boolean temporary =
                properties.getWorkDir() == null || properties.getWorkDir().isBlank();
        Path work;
        try {
            work = temporary
                    ? Files.createTempDirectory("shop-plugins-")
                    : Files.createDirectories(Path.of(properties.getWorkDir()));
        } catch (IOException e) {
            throw new UncheckedIOException("cannot create SPI plugin work directory", e);
        }
        SpiPackages packages =
                new SpiPackages(work, properties.effectiveSharedPackages(), clock.getIfAvailable(Clock::systemUTC));
        if (temporary) {
            packages.deleteWorkDirOnClose();
        }
        return packages.load(Path.of(properties.getPluginsDir()));
    }

    @Bean
    SpiConnections spiConnections(Environment environment) {
        return SpiConnections.from(environment);
    }

    @Bean
    BizConfigRegistry spiBizConfig(Environment environment, SpiConnections connections) {
        BizConfigRegistry registry =
                new BizConfigRegistry(new SpringBizConfigSource(environment), () -> BizCodeHierarchy.DOMAIN);
        registry.addValidator(candidate -> {
            List<String> violations = new ArrayList<>();
            for (String identity : candidate.identities()) {
                Map<String, Object> capabilities = candidate.config(identity).getMap("capabilities");
                capabilities.forEach((capability, value) -> {
                    if (value instanceof Map<?, ?> cap && cap.get("settings") instanceof Map<?, ?> settings) {
                        settings.forEach((code, s) -> {
                            if (s instanceof Map<?, ?> m
                                    && m.get("connection") instanceof String id
                                    && !connections.exists(id)) {
                                violations.add(
                                        identity + ": " + capability + "." + code + " uses unknown connection " + id);
                            }
                        });
                    }
                });
            }
            return violations;
        });
        registry.refresh();
        return registry;
    }

    /**
     * 场景包（平台 SPI 计划 R4）：包目录里加载成功的场景包按 {@code shop.biz.identities.<身份>.scenes}（读每个身份自己那一层，逐级叠加）与
     * {@code shop.spi.scene-order} 挂到根身份上；配置引用了没有加载的场景、或「取第一个」扩展点上有未声明先后的冲突时启动失败。
     */
    @Bean
    ScenePackages scenePackages(SpiPackages packages, SpiRuntimeProperties properties, Environment environment) {
        SceneSettings settings =
                SceneSettings.fromIdentities(new SpringBizConfigSource(environment).load(), properties.getSceneOrder());
        ScenePackages scenes = new ScenePackages(settings, packages.scenes());
        packages.onSceneReloaded(scenes::remount);
        return scenes;
    }

    @Bean
    SpiInvoker spiInvoker(
            SpiRuntimeProperties properties,
            SpiPackages packages,
            ScenePackages scenePackages,
            BizConfigRegistry spiBizConfig,
            SpiConnections connections,
            Environment environment,
            ObjectProvider<MeterRegistry> meters,
            ObjectProvider<Clock> clock,
            ObjectProvider<BusinessPlugin> platformPlugins) {
        MeterRegistry registry = meters.getIfAvailable();
        Map<String, String> params = invokerParameters(properties);
        // 场景包与平台默认包一样是纯内存判断、在调用线程上执行（R4）：不设并发上限，免得高峰时悄悄少打锂电池这类指示
        scenePackages.packageCodes().forEach(code -> params.put("maxConcurrentPerPlugin." + code, "0"));
        ShopInvocationGuard guard = new ShopInvocationGuard(
                BmfOptions.of(params),
                name -> new ChannelCircuitBreaker(
                        name,
                        ChannelCircuitBreaker.Settings.from(environment, name),
                        ShopInvocationGuard::outage,
                        ShopInvocationGuard.breakerOpen(),
                        registry));
        List<BusinessPlugin> platform =
                new ArrayList<>(platformPlugins.orderedStream().toList());
        platform.addAll(scenePackages.plugins());
        platform.forEach(p -> p.initialize(EnvEnum.UNKNOWN, BmfInvoker.getParameters()));
        Map<String, String> pluginLabels = new java.util.concurrent.ConcurrentHashMap<>();
        Clock c = clock.getIfAvailable(Clock::systemUTC);
        SpiMetrics metrics = new SpiMetrics(
                registry,
                name -> pluginLabels.computeIfAbsent(
                        name,
                        n -> packages.manager().snapshot().activePlugins().stream()
                                .filter(l -> l.plugins().stream().anyMatch(b -> n.equals(b.getName())))
                                .map(l -> l.coordinate().code())
                                .findFirst()
                                .orElse(n)),
                new RecentCalls(c));
        // 显式给出 ExtensionLoader：场景包重新启用后换了实现实例，要清掉它按业务包缓存的筛选结果（R4）
        com.yuanyuan.bmf.core.impl.DefaultExtensionLoader extensionLoader =
                new com.yuanyuan.bmf.core.impl.DefaultExtensionLoader();
        scenePackages.onRemount(extensionLoader::invalidateAll);
        ExtensionInvoker extensions = ExtensionInvoker.builder()
                .parameters(extensionInvokerParameters(params))
                .extensionLoader(extensionLoader)
                .selector(new PackagesAndPlatformSelector(packages, platform))
                .invocationGuard(guard)
                .listener(metrics)
                .build();
        return new SpiInvoker(
                packages,
                spiBizConfig,
                connections,
                new CredentialRefs(environment::getProperty),
                new InMemoryTokenCache(c, Duration.ofMinutes(5)),
                guard,
                extensions,
                metrics,
                properties,
                c);
    }

    /**
     * 平台默认包（平台 SPI 计划 R3）：平台模块里的扩展实现（Spring bean，继承 {@code PlatformExtension}）挂在根身份 {@code 2c} 上，随平台构建，
     * 不单独打包。实现依赖业务 bean、业务 bean 又依赖执行器，所以单例就绪后才收集（{@link ExtensionExecutor#afterSingletonsInstantiated}）。
     */
    @Bean
    PlatformDefaultPackage platformDefaultPackage(ObjectProvider<ExtensionPoint> impls) {
        return new PlatformDefaultPackage(() -> impls.stream().toList());
    }

    /** 扩展点执行器（专题“模型扩展与打标”§9；R3 起内部经 {@link SpiInvoker} 执行），单例就绪后校验全部实现，校验失败即启动失败。 */
    @Bean
    ExtensionExecutor extensionExecutor(
            SpiInvoker spiInvoker,
            PlatformDefaultPackage platformDefaultPackage,
            ScenePackages scenePackages,
            ObjectProvider<MeterRegistry> meters) {
        return ExtensionExecutor.deferred(spiInvoker, platformDefaultPackage, scenePackages, meters.getIfAvailable());
    }

    /**
     * 包启停状态与停用清单对齐（平台 SPI 计划 R6，变更 platform-spi #272）。清单由应用提供的 {@link SpiPackageStates.DisabledListSource}
     * 读（app 用平台配置的 SpiPackageStateApi 直接读表）；没有时（运行时单测）清单视为空。
     */
    @Bean
    SpiPackageStates spiPackageStates(
            SpiPackages packages,
            ObjectProvider<SpiPackageStates.DisabledListSource> source,
            SpiRuntimeProperties properties) {
        return new SpiPackageStates(
                packages,
                () -> {
                    SpiPackageStates.DisabledListSource s = source.getIfAvailable();
                    return s == null ? java.util.Optional.empty() : s.disabledList();
                },
                properties.getStateSyncInterval());
    }

    @Bean
    SpiPluginsHealthIndicator spiPluginsHealthIndicator(SpiPackages packages) {
        return new SpiPluginsHealthIndicator(packages);
    }
}
