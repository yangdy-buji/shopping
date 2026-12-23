package com.yuanyuan.channel.open.infrastructure;

import com.yuanyuan.channel.open.api.HumanVerificationApi;
import java.time.Clock;
import java.time.Duration;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * 人机验证装配：shop.channel.turnstile.enabled（默认 false）、site-key、secret-key、verify-url。
 * 开发与测试用官方测试 key：site 1x00000000000000000000AA；secret 1x0000000000000000000000000000000AA（总是通过）/
 * 2x0000000000000000000000000000000AA（总是失败）。生产 key 属外部条件（Cloudflare 站点）。
 *
 * <p>中国站用阿里云验证码 2.0：shop.channel.aliyun-captcha.*（默认关闭，cn-#98），启用且配置齐全时优先于 Turnstile。
 */
@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(AliyunCaptchaProperties.class)
class HumanVerificationConfiguration {

    @Bean
    HumanVerificationApi humanVerificationApi(
            @Value("${shop.channel.turnstile.enabled:false}") boolean enabled,
            @Value("${shop.channel.turnstile.site-key:}") String siteKey,
            @Value("${shop.channel.turnstile.secret-key:}") String secretKey,
            @Value("${shop.channel.turnstile.verify-url:https://challenges.cloudflare.com/turnstile/v0/siteverify}")
                    String verifyUrl,
            @Value("${shop.channel.turnstile.connect-timeout:PT2S}") Duration connectTimeout,
            @Value("${shop.channel.turnstile.read-timeout:PT3S}") Duration readTimeout,
            AliyunCaptchaProperties aliyun,
            Clock clock) {
        if (aliyun.enabled()) {
            return new AliyunCaptchaVerifier(aliyun, clock);
        }
        return new TurnstileVerifier(enabled, siteKey, secretKey, verifyUrl, connectTimeout, readTimeout);
    }
}
