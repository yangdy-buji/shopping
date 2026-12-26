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
 *   <li>物流提供方 {@code kdniao}（中国站 C3-3a，cn-#33）：同一个适配器，请求由接入包 {@code logistics-kdniao} 发出（连接按身份绑定，缺省 {@code kdniao-sf}）。
 *   <li>物流提供方 {@code sf}（中国站，cn-#126）：接入包 {@code logistics-sf}，连接 {@code sf-open}。
 *   <li>本部署启用哪些提供方由 {@code shop.channel.logistics.providers} 决定（缺省 easypost，profile cn 为 kdniao,sf）：只为启用的提前建熔断，
 *       {@link ChannelLogisticsService} 只路由启用的，第一个是缺省提供方。
 *   <li>地址校验：{@code shop.channel.logistics.address-verifier=stub}（缺省，平台默认实现，不调包）| {@code easypost}（经接入包，熔断
 *       {@code easypost-address} 同样提前建好；此时 {@code shop.channel.easypost.api-key} 必须配置，否则启动失败，同迁移前）。
 * </ul>
 */
@Configuration(proxyBeanMethods = false)
class LogisticsSpiConfiguration {

    /** 美国站的物流提供方（= 运行时熔断名、外呼日志与收件箱的 provider）。 */
    static final String EASYPOST = "easypost";

    /** 中国站的物流提供方（cn-#33）。 */
    static final String KDNIAO = "kdniao";

    /** 顺丰开放平台（中国站，cn-#126）。 */
    static final String SF = "sf";

    @Bean
    LogisticsProvider easyPostLogisticsProvider(
            SpiInvoker invoker,
            CarrierMappingSettings mappings,
            @Value("#{T(com.yuanyuan.common.site.SiteIdentity).code()}") String siteIdentity,
            @Value("${shop.channel.logistics.providers:easypost}") String enabled) {
        if (codes(enabled).contains(EASYPOST)) {
            invoker.registerBreaker(ShippingProvider.class, EASYPOST, null, "");
        }
        return new ShippingSpiAdapter(EASYPOST, invoker, mappings, siteIdentity);
    }

    @Bean
    LogisticsProvider kdniaoLogisticsProvider(
            SpiInvoker invoker,
            CarrierMappingSettings mappings,
            @Value("#{T(com.yuanyuan.common.site.SiteIdentity).code()}") String siteIdentity,
            @Value("${shop.channel.logistics.providers:easypost}") String enabled) {
        if (codes(enabled).contains(KDNIAO)) {
            invoker.registerBreaker(ShippingProvider.class, KDNIAO, null, "");
        }
        return new ShippingSpiAdapter(KDNIAO, invoker, mappings, siteIdentity);
    }

    @Bean
    LogisticsProvider sfLogisticsProvider(
            SpiInvoker invoker,
            CarrierMappingSettings mappings,
            @Value("#{T(com.yuanyuan.common.site.SiteIdentity).code()}") String siteIdentity,
            @Value("${shop.channel.logistics.providers:easypost}") String enabled) {
        if (codes(enabled).contains(SF)) {
            invoker.registerBreaker(ShippingProvider.class, SF, null, "eta");
        }
        return new ShippingSpiAdapter(SF, invoker, mappings, siteIdentity);
    }

    /** 逗号分隔的提供方列表（去空白、去空项，保持顺序）。 */
    static java.util.List<String> codes(String enabled) {
        return enabled == null
                ? java.util.List.of()
                : java.util.Arrays.stream(enabled.split(","))
                        .map(String::trim)
                        .filter(s -> !s.isEmpty())
                        .toList();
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
