package com.yuanyuan.channel.payment.infrastructure.legacy;

import com.yuanyuan.channel.payment.api.ChannelPaymentError;
import com.yuanyuan.channel.payment.domain.LegacyImpl;
import com.yuanyuan.channel.payment.domain.PaymentProvider;
import com.yuanyuan.common.BizException;
import com.yuanyuan.common.i18n.MessageText;
import com.yuanyuan.common.resilience.ChannelCircuitBreaker;
import io.micrometer.core.instrument.MeterRegistry;
import java.net.http.HttpClient;
import java.time.Clock;
import java.time.Duration;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.web.client.RestClient;

/**
 * 支付渠道旧实现的装配（平台 SPI 计划 M5：原 channel-payment 的 infrastructure 原样搬入 channel-payment-legacy）。两个 bean 带 {@link LegacyImpl}，
 * 只由 {@code PaymentCutoverRouter} 在开关 {@code spi.cutover.payment} 为 0 时使用；熔断的指标标签改为 {@code stripe-legacy} / {@code paypal-legacy}
 * （新实现的运行时熔断用 {@code stripe} / {@code paypal}，同名同标签的 Gauge 只会注册一次），配置键仍读 {@code shop.channel.breaker.stripe|paypal.*}。
 *
 * <p>支付渠道装配。Stripe 客户端在首次调用时才创建，API Key / webhook 密钥为空不影响启动（migrate 角色与无关测试照常启动）；
 * 超时：连接 3 秒、读取 10 秒，SDK 网络重试 1 次（带同一 Idempotency-Key，安全）。
 */
@Configuration(proxyBeanMethods = false)
class PaymentChannelConfiguration {

    /** 计入失败率的错误：渠道不可用类（超时、5xx、空响应、限流、鉴权失败）。卡被拒、状态不符、令牌无效是业务结果。 */
    private static final Set<String> OUTAGE = Set.of(
            ChannelPaymentError.CHANNEL_PAYMENT_UNAVAILABLE.code(),
            ChannelPaymentError.CHANNEL_PAYMENT_RATE_LIMITED.code(),
            ChannelPaymentError.CHANNEL_PAYMENT_AUTH_FAILED.code());

    static ChannelCircuitBreaker breaker(
            String channel, ChannelCircuitBreaker.Settings settings, MeterRegistry meters) {
        return new ChannelCircuitBreaker(
                channel,
                settings,
                e -> e instanceof BizException b && OUTAGE.contains(b.code()),
                () -> new BizException(
                        ChannelPaymentError.CHANNEL_PAYMENT_UNAVAILABLE,
                        MessageText.variant(ChannelPaymentError.CHANNEL_PAYMENT_UNAVAILABLE, "circuitOpen"),
                        Map.of(ChannelPaymentError.NOT_SENT_DETAIL, true)),
                meters);
    }

    @Bean
    @LegacyImpl
    PaymentProvider stripePaymentProvider(
            @Value("${shop.channel.stripe.api-key:}") String apiKey,
            @Value("${shop.channel.stripe.base-url:https://api.stripe.com}") String baseUrl,
            @Value("${shop.channel.stripe.webhook-secret:}") String webhookSecret,
            @Value("${shop.channel.stripe.connect-timeout-ms:2000}") int connectTimeoutMs,
            @Value("${shop.channel.stripe.read-timeout-ms:10000}") int readTimeoutMs,
            @Value("${shop.channel.stripe.max-network-retries:1}") int maxNetworkRetries,
            @Value("${shop.channel.stripe.webhook-tolerance-seconds:300}") long toleranceSeconds,
            @Value("${shop.channel.stripe.return-url:}") String returnUrl,
            ObjectProvider<MeterRegistry> meters,
            Environment env) {
        StripePaymentProvider stripe = new StripePaymentProvider(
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
        return new ChannelCircuitBreakingPaymentProvider(
                stripe,
                breaker("stripe-legacy", ChannelCircuitBreaker.Settings.from(env, "stripe"), meters.getIfAvailable()));
    }

    /**
     * PayPal 直连（迭代 5 切片 5E）。dev / staging 指向 paypal-mock，拿到沙箱凭证后切 https://api-m.sandbox.paypal.com
     * （docs/runbook/paypal-test-mode.md）。client-id / secret 为空不影响启动：调用报渠道不可用、收银台不展示 PayPal、webhook 一律拒绝。
     * 超时：连接 3 秒、读取 15 秒（PayPal capture 偶有较慢）。
     */
    @Bean
    @LegacyImpl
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
            ObjectProvider<Clock> clock,
            Environment env) {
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
        // HTTP/1.1：dev / 测试指向明文 paypal-mock，JDK 默认 HTTP_2 会发 h2c 升级（验证修复 iteration-5 #591）
        JdkClientHttpRequestFactory rf = new JdkClientHttpRequestFactory(HttpClient.newBuilder()
                .version(HttpClient.Version.HTTP_1_1)
                .connectTimeout(Duration.ofMillis(connectTimeoutMs))
                .followRedirects(HttpClient.Redirect.NEVER)
                .build());
        rf.setReadTimeout(Duration.ofMillis(readTimeoutMs));
        RestClient http = RestClient.builder().requestFactory(rf).build();
        RestClient certHttp = RestClient.builder().requestFactory(rf).build();
        PayPalWebhookVerifier verifier = new PayPalWebhookVerifier(
                hosts, certTrustPem, uri -> certHttp.get().uri(uri).retrieve().body(byte[].class), "paypal.com");
        return new ChannelCircuitBreakingPaymentProvider(
                new PayPalPaymentProvider(
                        props, http, verifier, meters.getIfAvailable(), clock.getIfAvailable(Clock::systemUTC)),
                breaker("paypal-legacy", ChannelCircuitBreaker.Settings.from(env, "paypal"), meters.getIfAvailable()));
    }
}
