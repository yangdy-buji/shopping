package com.yuanyuan.common;

import com.yuanyuan.common.cache.InProcessCacheInvalidation;
import com.yuanyuan.common.cache.LocalCacheInvalidation;
import com.yuanyuan.common.cache.RedisCacheInvalidation;
import com.yuanyuan.common.config.SysConfig;
import com.yuanyuan.common.crypto.AesGcmSecretCipher;
import com.yuanyuan.common.crypto.SecretCipher;
import com.yuanyuan.common.crypto.SecurityKeys;
import com.yuanyuan.common.event.ConsumedEventGuard;
import com.yuanyuan.common.event.EventDeadLetterStore;
import com.yuanyuan.common.event.TransientLockRetryInterceptor;
import com.yuanyuan.common.i18n.ShopMessages;
import com.yuanyuan.common.idempotency.IdempotencyStore;
import com.yuanyuan.common.idempotency.RedisIdempotencyStore;
import com.yuanyuan.common.job.JobHeartbeat;
import com.yuanyuan.common.log.BizCodeMdcInterceptor;
import com.yuanyuan.common.paytoken.PayTokenSigner;
import com.yuanyuan.common.redis.RedisListenerStartup;
import com.yuanyuan.common.storage.ObjectStorage;
import com.yuanyuan.common.storage.S3ObjectStorage;
import com.yuanyuan.common.storage.StorageProperties;
import com.yuanyuan.common.web.SecurityHeadersFilter;
import com.yuanyuan.common.web.SiteHostFilter;
import com.yuanyuan.common.web.TrustedProxyFilter;
import com.yuanyuan.common.web.auth.AccessInterceptor;
import com.yuanyuan.common.web.auth.CsrfFilter;
import io.micrometer.core.instrument.MeterRegistry;
import jakarta.servlet.DispatcherType;
import java.time.Clock;
import java.time.Duration;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.aop.support.DefaultPointcutAdvisor;
import org.springframework.aop.support.annotation.AnnotationMatchingPointcut;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.beans.factory.config.BeanDefinition;
import org.springframework.beans.factory.config.BeanPostProcessor;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Lazy;
import org.springframework.context.annotation.Role;
import org.springframework.core.Ordered;
import org.springframework.data.redis.connection.RedisConnectionFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.listener.RedisMessageListenerContainer;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.modulith.events.ApplicationModuleListener;
import org.springframework.web.servlet.LocaleResolver;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

/** 公共组件装配（自动配置，模块测试中同样生效）。 */
@AutoConfiguration(
        afterName = {
            "org.springframework.boot.jdbc.autoconfigure.JdbcClientAutoConfiguration",
            "org.springframework.boot.data.redis.autoconfigure.DataRedisAutoConfiguration",
            "org.springframework.boot.micrometer.metrics.autoconfigure.CompositeMeterRegistryAutoConfiguration"
        })
public class CommonConfiguration {

    @Bean
    @ConditionalOnBean(JdbcClient.class)
    @ConditionalOnMissingBean
    ConsumedEventGuard consumedEventGuard(JdbcClient jdbcClient) {
        return new ConsumedEventGuard(jdbcClient);
    }

    /** 事件发布登记的死信与分批清理（变更 iteration-5 #822）：worker 的补投任务与管理后台（web）共用。 */
    @Bean
    @ConditionalOnBean(JdbcClient.class)
    @ConditionalOnMissingBean
    EventDeadLetterStore eventDeadLetterStore(JdbcClient jdbcClient) {
        return new EventDeadLetterStore(jdbcClient);
    }

    @Bean
    @ConditionalOnClass(StringRedisTemplate.class)
    @ConditionalOnBean(StringRedisTemplate.class)
    @ConditionalOnMissingBean
    IdempotencyStore idempotencyStore(StringRedisTemplate redis) {
        return new RedisIdempotencyStore(redis);
    }

    /** Redis 订阅容器一律不在启动阶段阻塞或失败（变更 iteration-5 #300）。 */
    @Bean
    @ConditionalOnClass(RedisMessageListenerContainer.class)
    static BeanPostProcessor redisListenerAutoStartupOff() {
        return RedisListenerStartup.disableAutoStartup();
    }

    @Bean
    @ConditionalOnClass(RedisMessageListenerContainer.class)
    RedisListenerStartup redisListenerStartup(
            ObjectProvider<RedisMessageListenerContainer> containers,
            @Value("${shop.redis.listener-retry-interval:PT5S}") Duration retryInterval) {
        return new RedisListenerStartup(containers, retryInterval);
    }

    /** 进程内缓存跨实例失效（Redis pub/sub）的监听容器；只订阅 shop:cache-evict:* 频道。 */
    @Bean
    @ConditionalOnClass(StringRedisTemplate.class)
    @ConditionalOnBean({StringRedisTemplate.class, RedisConnectionFactory.class})
    @ConditionalOnMissingBean(name = "cacheInvalidationListenerContainer")
    RedisMessageListenerContainer cacheInvalidationListenerContainer(RedisConnectionFactory factory) {
        RedisMessageListenerContainer c = new RedisMessageListenerContainer();
        c.setConnectionFactory(factory);
        return c;
    }

    @Bean
    @ConditionalOnClass(StringRedisTemplate.class)
    @ConditionalOnBean(name = "cacheInvalidationListenerContainer")
    @ConditionalOnMissingBean(LocalCacheInvalidation.class)
    LocalCacheInvalidation redisCacheInvalidation(
            StringRedisTemplate redis, RedisMessageListenerContainer cacheInvalidationListenerContainer) {
        return new RedisCacheInvalidation(redis, cacheInvalidationListenerContainer);
    }

    /** 没有 Redis 时（纯模块测试）只在本进程回调。 */
    @Bean
    @ConditionalOnMissingBean(LocalCacheInvalidation.class)
    LocalCacheInvalidation inProcessCacheInvalidation() {
        return new InProcessCacheInvalidation();
    }

    /**
     * 模块事件监听的死锁 / 锁超时重试（排在事务拦截器之前，每次重试一个新事务；见 TransientLockRetryInterceptor）。
     * 基础设施角色：由 InfrastructureAdvisorAutoProxyCreator 织入（项目未引入 AspectJ）。
     */
    @Bean
    @Role(BeanDefinition.ROLE_INFRASTRUCTURE)
    @ConditionalOnProperty(prefix = "shop.events.listener-retry", name = "enabled", matchIfMissing = true)
    static DefaultPointcutAdvisor moduleListenerLockRetryAdvisor() {
        DefaultPointcutAdvisor advisor = new DefaultPointcutAdvisor(
                AnnotationMatchingPointcut.forMethodAnnotation(ApplicationModuleListener.class),
                new TransientLockRetryInterceptor(4, 50));
        advisor.setOrder(Ordered.HIGHEST_PRECEDENCE + 100);
        return advisor;
    }

    /**
     * 模块事件监听入口把事件的业务身份写进日志 MDC（biz_code，平台 SPI 计划 A7，变更 platform-spi #62）。排在锁重试之外（order 更小），
     * 重试告警与每次重试的事务内日志都带身份；异步执行器的切面在所有顾问之前，故 MDC 写在监听线程上。
     */
    @Bean
    @Role(BeanDefinition.ROLE_INFRASTRUCTURE)
    static DefaultPointcutAdvisor moduleListenerBizCodeMdcAdvisor() {
        DefaultPointcutAdvisor advisor = new DefaultPointcutAdvisor(
                AnnotationMatchingPointcut.forMethodAnnotation(ApplicationModuleListener.class),
                new BizCodeMdcInterceptor());
        advisor.setOrder(Ordered.HIGHEST_PRECEDENCE + 50);
        return advisor;
    }

    @Bean
    @ConditionalOnBean(MeterRegistry.class)
    @ConditionalOnMissingBean
    JobHeartbeat jobHeartbeat(MeterRegistry registry) {
        return new JobHeartbeat(registry);
    }

    @Bean
    @ConditionalOnMissingBean
    Clock clock() {
        // 按毫秒走：库里时间列一律 DATETIME(3)，MySQL 写入时对多余的小数位四舍五入；带微秒的 now 与刚写入的值比较
        // （如 updated_at < now）可能得出错误结论（迭代 2 设计变更 #34）
        return Clock.tick(Clock.systemUTC(), java.time.Duration.ofMillis(1));
    }

    /** 对象存储（S3 / MinIO）：配置了 bucket 才装配；预签名不走网络，测试无需 MinIO 容器。 */
    @Configuration(proxyBeanMethods = false)
    @ConditionalOnProperty(prefix = "shop.storage.s3", name = "bucket")
    @EnableConfigurationProperties(StorageProperties.class)
    static class StorageConfiguration {

        @Bean
        @ConditionalOnMissingBean
        ObjectStorage objectStorage(StorageProperties props, Clock clock) {
            return new S3ObjectStorage(props, clock);
        }

        @Bean
        @ConditionalOnProperty(prefix = "shop.storage.s3", name = "auto-create-bucket", havingValue = "true")
        ApplicationRunner objectStorageBucketInitializer(ObjectStorage storage) {
            return args -> {
                // MinIO 与后端同时启动时可能尚未就绪：后台线程重试，不阻塞启动
                if (storage instanceof S3ObjectStorage s3) {
                    Thread.ofVirtual().name("storage-bucket-init").start(() -> {
                        for (int i = 0; i < 10 && !s3.ensureBucket(); i++) {
                            try {
                                Thread.sleep(3000);
                            } catch (InterruptedException e) {
                                Thread.currentThread().interrupt();
                                return;
                            }
                        }
                    });
                }
            };
        }
    }

    /** 懒加载：只有用到加密或 HMAC 的模块（如 user）才要求配置密钥。 */
    @Bean
    @Lazy
    @ConditionalOnMissingBean
    SecurityKeys securityKeys(
            @Value("${shop.security.data-key:}") String dataKey, @Value("${shop.security.hmac-key:}") String hmacKey) {
        return SecurityKeys.fromBase64(dataKey, hmacKey);
    }

    @Bean
    @Lazy
    @ConditionalOnMissingBean
    SecretCipher secretCipher(SecurityKeys keys) {
        return new AesGcmSecretCipher(keys.dataKey());
    }

    /** 支付令牌签名（交易签发、支付验签，算法见 PayTokenSigner；迭代 2 设计变更 #60）。 */
    @Bean
    @Lazy
    @ConditionalOnMissingBean
    PayTokenSigner payTokenSigner(SecurityKeys keys) {
        return PayTokenSigner.fromHmacKey(keys.hmacKey());
    }

    /** 接口模块的鉴权与 CSRF（只在 Web 应用中装配）。 */
    @Configuration(proxyBeanMethods = false)
    @ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
    @ConditionalOnClass(WebMvcConfigurer.class)
    static class WebAuthConfiguration implements WebMvcConfigurer {

        private static final Logger log = LoggerFactory.getLogger(WebAuthConfiguration.class);

        private final Clock clock;

        WebAuthConfiguration(Clock clock) {
            this.clock = clock;
        }

        @Override
        public void addInterceptors(InterceptorRegistry registry) {
            registry.addInterceptor(new AccessInterceptor(clock)).addPathPatterns("/api/**");
        }

        @Bean
        FilterRegistrationBean<CsrfFilter> csrfFilter(
                @Value("${shop.security.secure-cookies:true}") boolean secure,
                ObjectProvider<ShopMessages> messages,
                ObjectProvider<LocaleResolver> localeResolver,
                @Value("${shop.b2b.allowed-origins:}") List<String> b2bOrigins,
                @Value("${shop.env:local}") String env,
                @Value("${shop.auth.header-session.enabled:false}") boolean headerSession) {
            // 拒绝文案按 Accept-Language 本地化（提示文案 I18N 第二阶段 Y 组，变更 iteration-4 #274）
            CsrfFilter filter = new CsrfFilter(
                    secure,
                    messages.getIfAvailable(),
                    localeResolver.getIfAvailable(),
                    b2bOrigins,
                    // 没配来源：只有 local / test / dev 放行，其余环境拒绝 B2B 全部写请求
                    CsrfFilter.b2bOriginOptional(env));
            filter.setHeaderSessionEnabled(headerSession);
            if (filter.rejectsAllB2bWrites()) {
                log.warn(
                        "shop.b2b.allowed-origins (B2B_ALLOWED_ORIGINS) is empty: all writes to /api/b2b are rejected");
            }
            FilterRegistrationBean<CsrfFilter> bean = new FilterRegistrationBean<>(filter);
            bean.addUrlPatterns("/api/*");
            // 在会话过滤器之后、业务之前；不依赖会话
            bean.setOrder(Ordered.HIGHEST_PRECEDENCE + 100);
            return bean;
        }

        /**
         * 来源 IP 只信任已知代理（迭代 4 #120，自查 U-02），替代 server.forward-headers-strategy: framework（应用配置改为 none）。
         * 最先执行：会话 Cookie 的 Secure、HSTS、限流与审计都要用解析后的 scheme 与来源 IP。
         * 可信网段 shop.security.trusted-proxies（环境变量 TRUSTED_PROXIES，逗号分隔 CIDR）：默认回环与 Docker 内网；生产填负载均衡所在子网。
         */
        @Bean
        FilterRegistrationBean<TrustedProxyFilter> trustedProxyFilter(
                @Value("${shop.security.trusted-proxies:127.0.0.0/8,::1/128,172.16.0.0/12,192.168.0.0/16}")
                        List<String> trustedProxies) {
            FilterRegistrationBean<TrustedProxyFilter> bean =
                    new FilterRegistrationBean<>(new TrustedProxyFilter(trustedProxies));
            bean.setDispatcherTypes(DispatcherType.REQUEST, DispatcherType.ASYNC, DispatcherType.ERROR);
            bean.setOrder(Ordered.HIGHEST_PRECEDENCE);
            return bean;
        }

        /** 请求编号（cn-#58）：紧跟可信代理，之后的过滤器报错也带编号。 */
        @Bean
        FilterRegistrationBean<com.yuanyuan.common.web.RequestIdFilter> requestIdFilter() {
            FilterRegistrationBean<com.yuanyuan.common.web.RequestIdFilter> bean =
                    new FilterRegistrationBean<>(new com.yuanyuan.common.web.RequestIdFilter());
            bean.setDispatcherTypes(DispatcherType.REQUEST, DispatcherType.ASYNC, DispatcherType.ERROR);
            bean.setOrder(Ordered.HIGHEST_PRECEDENCE + 1);
            return bean;
        }

        /**
         * 买家接口 Host 校验（中国站设计 §5.3，变更 cn-#4）：shop.site.hosts 为空不校验（美国站）；排在可信代理与安全头之后，
         * 主机取可信代理改写后的值。运行参数 site.extra-hosts 在此之外再放行（cn-#83，后台可改、即时生效）。
         */
        @Bean
        FilterRegistrationBean<SiteHostFilter> siteHostFilter(
                @Value("${shop.site.hosts:}") List<String> hosts,
                ObjectProvider<SysConfig> config,
                ObjectProvider<ShopMessages> messages,
                ObjectProvider<LocaleResolver> localeResolver) {
            SiteHostFilter filter = new SiteHostFilter(
                    hosts,
                    () -> {
                        SysConfig sysConfig = config.getIfAvailable();
                        return sysConfig == null ? "" : sysConfig.getString("site.extra-hosts", "");
                    },
                    messages.getIfAvailable(),
                    localeResolver.getIfAvailable());
            if (filter.enabled()) {
                log.info("buyer host check on: {} host(s) in shop.site.hosts", hosts.size());
            }
            FilterRegistrationBean<SiteHostFilter> bean = new FilterRegistrationBean<>(filter);
            bean.addUrlPatterns("/api/buyer/*");
            bean.setOrder(Ordered.HIGHEST_PRECEDENCE + 20);
            return bean;
        }

        /**
         * 客户端头与最低版本（中国站设计 §5.9 第 4 条，变更 cn-#28）：买家接口；排在 Host 校验之后、CSRF 之前。
         * shop.client.min-version.miniprogram / .app 为空不检查（美国站不设）。
         */
        @Bean
        FilterRegistrationBean<com.yuanyuan.common.web.ClientHeaderFilter> clientHeaderFilter(
                @Value("${shop.client.min-version.miniprogram:}") String miniprogram,
                @Value("${shop.client.min-version.app:}") String app,
                ObjectProvider<io.micrometer.core.instrument.MeterRegistry> meters,
                ObjectProvider<ShopMessages> messages,
                ObjectProvider<LocaleResolver> localeResolver) {
            java.util.Map<String, String> min = new java.util.HashMap<>();
            min.put(com.yuanyuan.common.web.ClientHeaders.MINIPROGRAM, miniprogram);
            min.put(com.yuanyuan.common.web.ClientHeaders.APP, app);
            FilterRegistrationBean<com.yuanyuan.common.web.ClientHeaderFilter> bean =
                    new FilterRegistrationBean<>(new com.yuanyuan.common.web.ClientHeaderFilter(
                            min, meters.getIfAvailable(), messages.getIfAvailable(), localeResolver.getIfAvailable()));
            bean.addUrlPatterns("/api/buyer/*");
            bean.setOrder(Ordered.HIGHEST_PRECEDENCE + 30);
            return bean;
        }

        /** 接口响应安全头（迭代 4 安全自查 S-04），最先执行，错误响应同样带上。 */
        @Bean
        FilterRegistrationBean<SecurityHeadersFilter> securityHeadersFilter() {
            FilterRegistrationBean<SecurityHeadersFilter> bean =
                    new FilterRegistrationBean<>(new SecurityHeadersFilter());
            bean.addUrlPatterns(
                    "/api/*", "/open/*", "/mcp", "/webhooks/*", "/skills/*", "/v3/api-docs/*", "/v3/api-docs");
            bean.setOrder(Ordered.HIGHEST_PRECEDENCE + 10);
            return bean;
        }
    }
}
