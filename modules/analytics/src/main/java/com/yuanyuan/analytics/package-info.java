/**
 * 流量分析（平台 SPI 计划 K1）：触点采集与合并、短链跳转与点击小时汇总、订单归因（三种模型）。设计分页：19-引流与流量分析「来源归因」「模块与数据表」；
 * 20-子系统联通性评审 B10、B11。同意状态读 user :: api 的 ConsentApi；订单匿名 id 与问卷归属读 trade :: api；
 * K3 支付后问卷与报表：毛利按包裹号读 settlement :: api 的 COGS 凭证（只对已发货子单）。
 * K2 漏斗事件：订阅交易、支付、履约事件与 web-buyer 记录写发件箱 ana_event_outbox，worker 经 SPI（契约 shop-spi-analytics）转发分析服务（PostHog），
 * 只发已同意分析的访客与用户；后台漏斗经同一契约的漏斗端口查询。
 */
@org.springframework.modulith.ApplicationModule(
        id = "analytics",
        displayName = "流量分析",
        allowedDependencies = {"config :: api", "user :: api", "trade :: api", "settlement :: api"})
package com.yuanyuan.analytics;
