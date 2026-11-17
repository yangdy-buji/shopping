package com.yuanyuan.spi.runtime;

import com.yuanyuan.bmf.BmfInvoker;
import com.yuanyuan.bmf.ExtensionInvoker;
import com.yuanyuan.bmf.config.BizConfigRegistry;
import com.yuanyuan.bmf.core.BmfOptions;
import com.yuanyuan.bmf.plugin.BusinessPlugin;
import com.yuanyuan.bmf.plugin.EnvEnum;
import com.yuanyuan.bmf.spec.BizCodeHierarchy;
import com.yuanyuan.common.resilience.ChannelCircuitBreaker;
import com.yuanyuan.spi.runtime.config.SpiConnections;
import com.yuanyuan.spi.runtime.config.SpringBizConfigSource;
import com.yuanyuan.spi.runtime.credential.CredentialRefs;
import com.yuanyuan.spi.runtime.credential.InMemoryTokenCache;
import com.yuanyuan.spi.runtime.guard.ShopInvocationGuard;
import com.yuanyuan.spi.runtime.observe.SpiMetrics;
import com.yuanyuan.spi.runtime.observe.SpiPluginsHealthIndicator;
import com.yuanyuan.spi.runtime.plugin.PackagesAndPlatformSelector;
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
        params.put("wrapInvocationErrors", "true");
        params.put("selectionCache", String.valueOf(p.isSelectionCache()));
        p.getTimeoutMs().forEach((code, ms) -> {
            if (ms != null && ms > 0) {
                params.put("invocationTimeoutMillis." + code, String.valueOf(ms));
            }
        });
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

    @Bean
    SpiInvoker spiInvoker(
            SpiRuntimeProperties properties,
            SpiPackages packages,
            BizConfigRegistry spiBizConfig,
            SpiConnections connections,
            Environment environment,
            ObjectProvider<MeterRegistry> meters,
            ObjectProvider<Clock> clock,
            ObjectProvider<BusinessPlugin> platformPlugins) {
        MeterRegistry registry = meters.getIfAvailable();
        Map<String, String> params = invokerParameters(properties);
        ShopInvocationGuard guard = new ShopInvocationGuard(
                BmfOptions.of(params),
                name -> new ChannelCircuitBreaker(
                        name,
                        ChannelCircuitBreaker.Settings.from(environment, name),
                        ShopInvocationGuard::outage,
                        ShopInvocationGuard.breakerOpen(),
                        registry));
        List<BusinessPlugin> platform = platformPlugins.orderedStream().toList();
        platform.forEach(p -> p.initialize(EnvEnum.UNKNOWN, BmfInvoker.getParameters()));
        Map<String, String> pluginLabels = new java.util.concurrent.ConcurrentHashMap<>();
        SpiMetrics metrics = new SpiMetrics(
                registry,
                name -> pluginLabels.computeIfAbsent(
                        name,
                        n -> packages.manager().snapshot().activePlugins().stream()
                                .filter(l -> l.plugins().stream().anyMatch(b -> n.equals(b.getName())))
                                .map(l -> l.coordinate().code())
                                .findFirst()
                                .orElse(n)));
        ExtensionInvoker extensions = ExtensionInvoker.builder()
                .parameters(params)
                .selector(new PackagesAndPlatformSelector(packages, platform))
                .invocationGuard(guard)
                .listener(metrics)
                .build();
        Clock c = clock.getIfAvailable(Clock::systemUTC);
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

    @Bean
    SpiPluginsHealthIndicator spiPluginsHealthIndicator(SpiPackages packages) {
        return new SpiPluginsHealthIndicator(packages);
    }
}
