/**
 * 智能选品（平台 SPI 计划 X1 起）。设计分页：18-智能选品「热度信号来源」「热度来源 SPI」「模块、SPI 与数据表」「成本、合规与风险」；20-子系统联通性评审 A5。
 * X1：热度来源配置、每日采集（任务 selection.signal-collect）与人工导入；来源经 SPI（契约 shop-spi-trend），站内、人工、网页搜索三个来源是本模块的
 * 平台默认提供方。AI 只经 agent :: api；站内数据只经 analytics、search 的 api。
 * X2：流水线（归一聚类、货源匹配、测算与硬过滤、六维打分、AI 分析报告，任务 selection.pipeline）；货源只经 supply :: api，类目与品牌词只经 product :: api。
 * X4：上架后复盘（任务 selection.review-cards、selection.hit-rate）：销量经 trade :: api、售后经 aftersale :: api、货源经 supply :: api、
 * 渠道经 analytics :: api，加推草稿经 growth :: api。
 */
@org.springframework.modulith.ApplicationModule(
        id = "selection",
        displayName = "智能选品",
        allowedDependencies = {
            "config :: api",
            "agent :: api",
            "analytics :: api",
            "search :: api",
            "supply :: api",
            "product :: api",
            "trade :: api",
            "aftersale :: api",
            "growth :: api"
        })
package com.yuanyuan.selection;
