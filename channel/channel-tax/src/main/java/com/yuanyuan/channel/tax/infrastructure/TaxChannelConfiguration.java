package com.yuanyuan.channel.tax.infrastructure;

import com.yuanyuan.common.resilience.ChannelCircuitBreaker;
import io.micrometer.core.instrument.MeterRegistry;
import java.net.http.HttpClient;
import java.time.Duration;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnExpression;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;
import org.springframework.http.HttpHeaders;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.json.JsonMapper;

/**
 * 税务渠道装配：配置了 Stripe 密钥（shop.channel.tax.stripe.api-key，环境变量 / Secrets Manager）才创建 Stripe Tax 客户端；
 * 未配置时只有降级估算。是否实际调用 Stripe Tax 还受功能开关 tax.stripe 控制（见 TaxProviderService）。
 */
@Configuration(proxyBeanMethods = false)
class TaxChannelConfiguration {

    @Bean
    @ConditionalOnExpression("!'${shop.channel.tax.stripe.api-key:}'.isBlank()")
    StripeTaxClient stripeTaxClient(
            @Value("${shop.channel.tax.stripe.api-key}") String apiKey,
            @Value("${shop.channel.tax.stripe.base-url:https://api.stripe.com}") String baseUrl,
            @Value("${shop.channel.tax.stripe.timeout:PT1.5S}") Duration timeout,
            @Value("${shop.channel.tax.stripe.retries:1}") int retries,
            JsonMapper json,
            Environment env,
            ObjectProvider<MeterRegistry> meters) {
        // HTTP/1.1：dev / 测试指向明文 stripe-mock，JDK 默认 HTTP_2 会发 h2c 升级（验证修复 iteration-5 #591）
        JdkClientHttpRequestFactory rf = new JdkClientHttpRequestFactory(HttpClient.newBuilder()
                .version(HttpClient.Version.HTTP_1_1)
                .connectTimeout(timeout)
                .build());
        rf.setReadTimeout(timeout);
        RestClient http = RestClient.builder()
                .baseUrl(baseUrl)
                .requestFactory(rf)
                .defaultHeader(HttpHeaders.AUTHORIZATION, "Bearer " + apiKey)
                .defaultHeader(HttpHeaders.ACCEPT, "application/json")
                .build();
        return new StripeTaxClient(
                http,
                json,
                retries,
                StripeTaxClient.breaker(
                        ChannelCircuitBreaker.Settings.from(env, "stripe-tax"), meters.getIfAvailable()));
    }
}
