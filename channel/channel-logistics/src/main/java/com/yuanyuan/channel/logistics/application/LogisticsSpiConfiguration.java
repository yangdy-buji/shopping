package com.yuanyuan.channel.logistics.application;

import com.yuanyuan.channel.logistics.api.AddressVerifier;
import com.yuanyuan.channel.logistics.api.LogisticsProvider;
import com.yuanyuan.channel.logistics.infrastructure.StubAddressVerifier;
import com.yuanyuan.spi.logistics.ShippingProvider;
import com.yuanyuan.spi.runtime.SpiInvoker;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * 物流渠道装配（平台 SPI 计划 M3，取代迁移前的 {@code LogisticsChannelConfiguration}）：
 *
 * <ul>
 *   <li>物流提供方 {@code easypost}：{@link ShippingSpiAdapter}，请求由接入包 {@code logistics-easypost} 发出（连接 {@code easypost-main}，取值与
 *       {@code shop.channel.easypost.*} 同源）。启动时提前建好运行时熔断 {@code easypost}，指标 {@code shop_channel_breaker_state{channel="easypost"}}
 *       启动即注册（同迁移前）。
 *   <li>地址校验：{@code shop.channel.logistics.address-verifier=stub}（缺省，平台默认实现，不调包）| {@code easypost}（经接入包，熔断
 *       {@code easypost-address} 同样提前建好；此时 {@code shop.channel.easypost.api-key} 必须配置，否则启动失败，同迁移前）。
 * </ul>
 */
@Configuration(proxyBeanMethods = false)
class LogisticsSpiConfiguration {

    /** 一期唯一的物流提供方（= 运行时熔断名、外呼日志与收件箱的 provider）。 */
    static final String EASYPOST = "easypost";

    @Bean
    LogisticsProvider easyPostLogisticsProvider(
            SpiInvoker invoker,
            CarrierMappingSettings mappings,
            @Value("#{T(com.yuanyuan.common.site.SiteIdentity).code()}") String siteIdentity) {
        invoker.registerBreaker(ShippingProvider.class, EASYPOST, null, "");
        return new ShippingSpiAdapter(EASYPOST, invoker, mappings, siteIdentity);
    }

    @Bean
    AddressVerifier addressVerifier(
            @Value("${shop.channel.logistics.address-verifier:stub}") String mode,
            @Value("${shop.channel.easypost.api-key:}") String apiKey,
            @Value("#{T(com.yuanyuan.common.site.SiteIdentity).code()}") String siteIdentity,
            SpiInvoker invoker) {
        if (!EASYPOST.equals(mode)) {
            return new StubAddressVerifier();
        }
        if (apiKey.isBlank()) {
            throw new IllegalStateException("shop.channel.easypost.api-key must be set when address-verifier=easypost");
        }
        invoker.registerBreaker(ShippingProvider.class, EASYPOST, null, "address");
        return new AddressVerifierSpiAdapter(invoker, siteIdentity);
    }
}
