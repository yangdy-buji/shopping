package com.yuanyuan.channel.payment.infrastructure;

import com.yuanyuan.channel.payment.domain.PaymentProvider;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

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
            @Value("${shop.channel.stripe.connect-timeout-ms:3000}") int connectTimeoutMs,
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
}
