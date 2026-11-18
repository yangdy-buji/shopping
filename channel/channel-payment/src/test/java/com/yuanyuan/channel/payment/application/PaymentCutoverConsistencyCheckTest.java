package com.yuanyuan.channel.payment.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.yuanyuan.spi.runtime.config.SpiConnections;
import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.source.ConfigurationPropertySources;
import org.springframework.mock.env.MockEnvironment;

/**
 * 同一外部账号的启动检查（平台 SPI 计划 M5）。连接的凭证引用写 {@code env:shop.channel.stripe.apikey}：Spring 的属性名宽松匹配让它读到旧配置
 * {@code shop.channel.stripe.api-key} 的同一个值（集成测试用 DynamicPropertySource 设旧属性，新连接自动跟上）。
 */
class PaymentCutoverConsistencyCheckTest {

    static MockEnvironment env(String profile, String legacyKey) {
        MockEnvironment env = new MockEnvironment();
        env.setActiveProfiles(profile);
        env.setProperty("shop.channel.stripe.api-key", legacyKey);
        env.setProperty("shop.channel.stripe.webhook-secret", "whsec_1");
        env.setProperty("shop.channel.paypal.client-id", "cid");
        env.setProperty("shop.channel.paypal.client-secret", "csec");
        env.setProperty("shop.channel.paypal.webhook-id", "WH-1");
        env.setProperty("shop.biz.connections.stripe-vsmall.provider", "stripe");
        env.setProperty("shop.biz.connections.stripe-vsmall.credentials.apiKey", "env:shop.channel.stripe.apikey");
        env.setProperty(
                "shop.biz.connections.stripe-vsmall.credentials.webhookSecret",
                "env:shop.channel.stripe.webhooksecret");
        env.setProperty("shop.biz.connections.paypal-vsmall.provider", "paypal");
        env.setProperty("shop.biz.connections.paypal-vsmall.settings.client-id", "cid");
        env.setProperty(
                "shop.biz.connections.paypal-vsmall.credentials.clientSecret", "env:shop.channel.paypal.clientsecret");
        env.setProperty(
                "shop.biz.connections.paypal-vsmall.credentials.webhookId", "env:shop.channel.paypal.webhookid");
        ConfigurationPropertySources.attach(env);
        return env;
    }

    static PaymentCutoverConsistencyCheck check(MockEnvironment env) {
        return new PaymentCutoverConsistencyCheck(env, SpiConnections.from(env));
    }

    @Test
    void connectionCredentialsFollowTheLegacyPropertiesThroughRelaxedNames() {
        MockEnvironment env = env("staging", "sk_live_same");
        assertThat(check(env).mismatches()).isEmpty();
        assertThatCode(() -> check(env).afterPropertiesSet()).doesNotThrowAnyException();
    }

    @Test
    void inconsistentKeyFailsStartupOutsideLocalAndTest() {
        MockEnvironment env = env("staging", "sk_live_legacy");
        // 连接改指向另一个变量：两套实现会收款到不同账号
        env.setProperty("shop.biz.connections.stripe-vsmall.credentials.apiKey", "env:OTHER_STRIPE_KEY");
        env.setProperty("OTHER_STRIPE_KEY", "sk_live_other");
        assertThat(check(env).mismatches()).containsExactly("stripe.api-key");
        assertThatThrownBy(() -> check(env).afterPropertiesSet())
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("stripe.api-key")
                .hasMessageNotContaining("sk_live");
    }

    @Test
    void inconsistentKeyOnlyWarnsInTest() {
        MockEnvironment env = env("test", "sk_test_legacy");
        env.setProperty("shop.biz.connections.paypal-vsmall.settings.client-id", "other");
        assertThat(check(env).mismatches()).containsExactly("paypal.client-id");
        assertThatCode(() -> check(env).afterPropertiesSet()).doesNotThrowAnyException();
    }
}
