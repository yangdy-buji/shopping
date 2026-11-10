package com.yuanyuan.channel.logistics.infrastructure;

import com.yuanyuan.channel.logistics.api.AddressVerifier;
import com.yuanyuan.channel.logistics.api.LogisticsProvider;
import com.yuanyuan.common.resilience.ChannelCircuitBreaker;
import io.micrometer.core.instrument.MeterRegistry;
import java.net.http.HttpClient;
import java.time.Duration;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;
import org.springframework.http.HttpHeaders;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.web.client.RestClient;

/** 物流渠道装配：shop.channel.logistics.address-verifier = stub（默认，测试 key 到位前）| easypost。 */
@Configuration(proxyBeanMethods = false)
class LogisticsChannelConfiguration {

    @Bean
    AddressVerifier addressVerifier(
            @Value("${shop.channel.logistics.address-verifier:stub}") String mode,
            @Value("${shop.channel.easypost.base-url:https://api.easypost.com}") String baseUrl,
            @Value("${shop.channel.easypost.api-key:}") String apiKey,
            @Value("${shop.channel.easypost.address-connect-timeout:PT2S}") Duration connectTimeout,
            @Value("${shop.channel.easypost.address-read-timeout:PT3S}") Duration readTimeout,
            Environment env,
            ObjectProvider<MeterRegistry> meters) {
        if (!"easypost".equals(mode)) {
            return new StubAddressVerifier();
        }
        if (apiKey.isBlank()) {
            throw new IllegalStateException("shop.channel.easypost.api-key must be set when address-verifier=easypost");
        }
        // HTTP/1.1：dev / 测试指向明文 easypost-mock，JDK 默认 HTTP_2 会发 h2c 升级（验证修复 iteration-5 #591）
        JdkClientHttpRequestFactory rf = new JdkClientHttpRequestFactory(HttpClient.newBuilder()
                .version(HttpClient.Version.HTTP_1_1)
                .connectTimeout(connectTimeout)
                .build());
        rf.setReadTimeout(readTimeout);
        RestClient http = RestClient.builder()
                .baseUrl(baseUrl)
                .requestFactory(rf)
                .defaultHeaders(h -> h.setBasicAuth(apiKey, ""))
                .defaultHeader(HttpHeaders.ACCEPT, "application/json")
                .build();
        return new EasyPostAddressVerifier(
                http,
                EasyPostAddressVerifier.breaker(
                        ChannelCircuitBreaker.Settings.from(env, "easypost-address"), meters.getIfAvailable()));
    }

    /**
     * EasyPost 物流供应商（取号面单、作废、轨迹、webhook）。dev / staging 指向 easypost-mock；api-key 为空时调用即报渠道不可用，webhook-secret 为空时一律拒绝。
     * label-fetch-base-url：服务端下载面单（合并打印）时把面单地址的 host 换成内部可达地址（compose 中为 http://easypost-mock:12112）。
     * 超时：shop.channel.easypost.connect-timeout / read-timeout，默认连接 3 秒、读取 10 秒（非功能与安全基线 §4，面单购买允许较长）。
     */
    @Bean
    LogisticsProvider easyPostLogisticsProvider(
            @Value("${shop.channel.easypost.base-url:https://api.easypost.com}") String baseUrl,
            @Value("${shop.channel.easypost.api-key:}") String apiKey,
            @Value("${shop.channel.easypost.webhook-secret:}") String webhookSecret,
            @Value("${shop.channel.easypost.label-fetch-base-url:}") String labelFetchBaseUrl,
            @Value("${shop.channel.easypost.connect-timeout:PT3S}") Duration connectTimeout,
            @Value("${shop.channel.easypost.read-timeout:PT10S}") Duration readTimeout,
            CarrierMappingMapper mappings,
            Environment env,
            ObjectProvider<MeterRegistry> meters) {
        // HTTP/1.1：dev / 测试指向明文 easypost-mock，JDK 默认 HTTP_2 会发 h2c 升级（验证修复 iteration-5 #591）
        JdkClientHttpRequestFactory rf = new JdkClientHttpRequestFactory(HttpClient.newBuilder()
                .version(HttpClient.Version.HTTP_1_1)
                .connectTimeout(connectTimeout)
                .build());
        rf.setReadTimeout(readTimeout);
        RestClient http = RestClient.builder()
                .baseUrl(baseUrl)
                .requestFactory(rf)
                .defaultHeaders(h -> h.setBasicAuth(apiKey.isBlank() ? "missing" : apiKey, ""))
                .defaultHeader(HttpHeaders.ACCEPT, "application/json")
                .build();
        return new ChannelCircuitBreakingLogisticsProvider(
                new EasyPostLogisticsProvider(http, webhookSecret, labelFetchBaseUrl, mappings),
                ChannelCircuitBreakingLogisticsProvider.breaker(
                        ChannelCircuitBreaker.Settings.from(env, "easypost"), meters.getIfAvailable()));
    }
}
