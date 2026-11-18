package com.yuanyuan.app;

import com.yuanyuan.config.api.SpiPackageStateApi;
import com.yuanyuan.spi.runtime.plugin.SpiPackageStates;
import java.util.Optional;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * SPI 包启停清单的来源（平台 SPI 计划 R6，变更 platform-spi #272）：运行时不依赖平台配置模块，由应用把
 * {@link SpiPackageStateApi#disabled()}（直接读 sys_config 这一行，不经 30 秒快照）接给 {@link SpiPackageStates}。
 */
@Configuration(proxyBeanMethods = false)
class SpiStateConfiguration {

    @Bean
    SpiPackageStates.DisabledListSource spiDisabledPackages(SpiPackageStateApi states) {
        return () -> Optional.of(String.join(",", states.disabled()));
    }
}
