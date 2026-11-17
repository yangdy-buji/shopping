/**
 * 流量分析（平台 SPI 计划 K1）：触点采集与合并、短链跳转与点击小时汇总、订单归因（三种模型）。设计分页：19-引流与流量分析「来源归因」「模块与数据表」；
 * 20-子系统联通性评审 B10、B11。config :: api 预留给 K3（报表参数）；同意状态读 user :: api 的 ConsentApi；订单匿名 id 读 trade :: api。
 */
@org.springframework.modulith.ApplicationModule(
        id = "analytics",
        displayName = "流量分析",
        allowedDependencies = {"config :: api", "user :: api", "trade :: api"})
package com.yuanyuan.analytics;
