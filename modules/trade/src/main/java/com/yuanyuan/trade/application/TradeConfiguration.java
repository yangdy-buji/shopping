package com.yuanyuan.trade.application;

import com.yuanyuan.trade.domain.DefaultOrderActionPolicy;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** 交易模块装配：可执行操作的唯一判定（OrderActionPolicy 与 OrderActionCalculator 是同一实现）。 */
@Configuration(proxyBeanMethods = false)
class TradeConfiguration {

    @Bean
    DefaultOrderActionPolicy orderActionPolicy() {
        return new DefaultOrderActionPolicy();
    }
}
