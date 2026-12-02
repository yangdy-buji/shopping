package com.yuanyuan.channel.open.application;

import com.yuanyuan.channel.open.domain.SupportProvider;
import com.yuanyuan.spi.runtime.SpiInvoker;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * 客服工具装配（平台 SPI 计划 M2）：平台认识的工具一个 {@link SupportSpiAdapter}（{@code SupportToolService} 按大写 provider 路由，不认识的
 * CHANNEL_OPEN_PROVIDER_UNKNOWN）。一期只有通用桩 {@code STUB}（接入包 {@code support-stub}，提供方 {@code stub}）；选定 Gorgias / Zendesk 后
 * 加一个接入包、在这里加一个 bean、在 {@code shop.biz} 里加绑定与连接。
 */
@Configuration(proxyBeanMethods = false)
class SupportToolConfiguration {

    @Bean
    SupportProvider stubSupportTool(
            SpiInvoker invoker, @Value("#{T(com.yuanyuan.common.site.SiteIdentity).code()}") String siteIdentity) {
        return new SupportSpiAdapter(invoker, "STUB", siteIdentity);
    }
}
