package com.yuanyuan.channel.tax.application;

import com.yuanyuan.spi.runtime.SpiInvoker;
import com.yuanyuan.spi.tax.TaxEngineProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnExpression;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * 税务引擎装配（平台 SPI 计划 M4）：配置了引擎密钥（{@code shop.channel.tax.stripe.api-key}，环境变量 STRIPE_TAX_API_KEY，缺省取 STRIPE_API_KEY）
 * 才装配 {@link SpiTaxEngine}；未配置时只有备用税率估算——与迁移前「有密钥才创建 StripeTaxClient」的口径相同（是否实际调用还受功能开关 tax.stripe 控制）。
 * 密钥本身由运行时按连接 {@code stripe-tax-main} 的凭证引用读取（同一属性），平台这里只判断「配没配」。
 *
 * <p>装配时提前建好运行时熔断 {@code stripe-tax}（默认连接用提供方 code 作名字），指标 {@code shop_channel_breaker_state{channel="stripe-tax"}}
 * 启动即注册，告警规则「税务降级」原样生效（迁移前旧客户端的熔断也是有密钥时启动即注册）。
 */
@Configuration(proxyBeanMethods = false)
class TaxEngineConfiguration {

    /** 一期唯一的税务提供方（= 熔断名）。 */
    static final String STRIPE_TAX = "stripe-tax";

    @Bean
    @ConditionalOnExpression("!'${shop.channel.tax.stripe.api-key:}'.isBlank()")
    SpiTaxEngine spiTaxEngine(
            SpiInvoker invoker, @Value("#{T(com.yuanyuan.common.site.SiteIdentity).code()}") String siteIdentity) {
        invoker.registerBreaker(TaxEngineProvider.class, STRIPE_TAX, null, "");
        return new SpiTaxEngine(invoker, siteIdentity);
    }
}
