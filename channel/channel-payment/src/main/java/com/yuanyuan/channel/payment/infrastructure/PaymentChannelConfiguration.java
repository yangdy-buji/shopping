package com.yuanyuan.channel.payment.infrastructure;

import com.yuanyuan.channel.payment.domain.PaymentProvider;
import io.micrometer.core.instrument.MeterRegistry;
import java.net.http.HttpClient;
import java.time.Clock;
import java.time.Duration;
import java.util.Arrays;
import java.util.List;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.web.client.RestClient;

/**
 * 支付渠道装配。Stripe 客户端在首次调用时才创建，API Key / webhook 密钥为空不影响启动（migrate 角色与无关测试照常启动）；
 * 超时：连接 3 秒、读取 10 秒，SDK 网络重试 1 次（带同一 Idempotency-Key，安全）。
 */
@Configuration(proxyBeanMethods = false)
class PaymentChannelConfiguration {

    @Bean
    PaymentProvider stripePaymentProvider(
            @Value("${shop.channel.stripe.api-key:}") String apiKey,
            @Value("${shop.channel.stripe.base-url:https://api.stripe.com}") String baseUrl,
            @Value("${shop.channel.stripe.webhook-secret:}") String webhookSecret,
            @Value("${shop.channel.stripe.connect-timeout-ms:2000}") int connectTimeoutMs,
            @Value("${shop.channel.stripe.read-timeout-ms:10000}") int readTimeoutMs,
            @Value("${shop.channel.stripe.max-network-retries:1}") int maxNetworkRetries,
            @Value("${shop.channel.stripe.webhook-tolerance-seconds:300}") long toleranceSeconds,
            @Value("${shop.channel.stripe.return-url:}") String returnUrl,
            ObjectProvider<MeterRegistry> meters) {
        return new StripePaymentProvider(
                new StripeProperties(
                        apiKey,
                        baseUrl,
                        webhookSecret,
                        connectTimeoutMs,
                        readTimeoutMs,
                        maxNetworkRetries,
                        toleranceSeconds,
                        returnUrl),
                meters.getIfAvailable());
    }

    /**
     * PayPal 直连（迭代 5 切片 5E）。dev / staging 指向 paypal-mock，拿到沙箱凭证后切 https://api-m.sandbox.paypal.com
     * （docs/runbook/paypal-test-mode.md）。client-id / secret 为空不影响启动：调用报渠道不可用、收银台不展示 PayPal、webhook 一律拒绝。
     * 超时：连接 3 秒、读取 15 秒（PayPal capture 偶有较慢）。
     */
    @Bean
    PaymentProvider payPalPaymentProvider(
            @Value("${shop.channel.paypal.base-url:https://api-m.paypal.com}") String baseUrl,
            @Value("${shop.channel.paypal.client-id:}") String clientId,
            @Value("${shop.channel.paypal.client-secret:}") String clientSecret,
            @Value("${shop.channel.paypal.webhook-id:}") String webhookId,
            @Value("${shop.channel.paypal.webhook-verification:api}") String verification,
            @Value("${shop.channel.paypal.cert-hosts:}") String certHosts,
            @Value("${shop.channel.paypal.cert-trust-pem:}") String certTrustPem,
            @Value("${shop.channel.paypal.environment:}") String environment,
            @Value("${shop.channel.paypal.brand-name:}") String brandName,
            @Value("${shop.channel.paypal.connect-timeout-ms:3000}") int connectTimeoutMs,
            @Value("${shop.channel.paypal.read-timeout-ms:15000}") int readTimeoutMs,
            ObjectProvider<MeterRegistry> meters,
            ObjectProvider<Clock> clock) {
        List<String> hosts = certHosts == null || certHosts.isBlank()
                ? PayPalProperties.DEFAULT_CERT_HOSTS
                : Arrays.stream(certHosts.split(","))
                        .map(String::trim)
                        .filter(h -> !h.isEmpty())
                        .toList();
        PayPalProperties props = new PayPalProperties(
                baseUrl,
                clientId,
                clientSecret,
                webhookId,
                verification,
                hosts,
                certTrustPem,
                environment,
                brandName,
                connectTimeoutMs,
                readTimeoutMs);
        JdkClientHttpRequestFactory rf = new JdkClientHttpRequestFactory(HttpClient.newBuilder()
                .connectTimeout(Duration.ofMillis(connectTimeoutMs))
                .followRedirects(HttpClient.Redirect.NEVER)
                .build());
        rf.setReadTimeout(Duration.ofMillis(readTimeoutMs));
        RestClient http = RestClient.builder().requestFactory(rf).build();
        RestClient certHttp = RestClient.builder().requestFactory(rf).build();
        PayPalWebhookVerifier verifier = new PayPalWebhookVerifier(
                hosts, certTrustPem, uri -> certHttp.get().uri(uri).retrieve().body(byte[].class), "paypal.com");
        return new PayPalPaymentProvider(
                props, http, verifier, meters.getIfAvailable(), clock.getIfAvailable(Clock::systemUTC));
    }
}
