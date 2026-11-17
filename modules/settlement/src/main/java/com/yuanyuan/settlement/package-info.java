/**
 * 资金与结算。设计分页：09-资金与结算。trade :: api 只用 OrderBizCodeQueryApi 取凭证业务身份（平台 SPI 计划 A6，变更 platform-spi #49；
 * 交易不依赖结算，不成环）。
 */
@org.springframework.modulith.ApplicationModule(
        id = "settlement",
        displayName = "资金与结算",
        allowedDependencies = {"config :: api", "payment :: api", "trade :: api"})
package com.yuanyuan.settlement;
