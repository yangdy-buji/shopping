/**
 * AI 智能体底座（平台 SPI 计划 N1 起）。N1：AI 模型网关 {@code AiModelGateway}——平台唯一的 AI 调用入口（开关 {@code agent.ai}、月预算与角色子预算、
 * 提示词版本、个人信息守卫、审计、结构化输出校验、批量）；N2 在本模块加动作网关与收件箱。设计分页：21-AI 驱动的全链路自动化「组成」「护栏」「成本」；
 * 20-子系统联通性评审 A9 与模块命名表。AI 模型经 SPI（契约 shop-spi-ai）调用，接入包不在平台 classpath。config :: api 预留给 N2（动作级别与限额配置）。
 * G1：公共素材库 {@code AssetApi}（来源与授权范围）与内容红线检查器 {@code ContentGuardApi}（经 product :: api 复用合规规则库）；
 * 货源图片经事件 {@code SourceProductImported} 登记（supply 不依赖 agent）。设计分页：19-引流与流量分析「AI 内容生成」、20 评审页 A8。
 */
@org.springframework.modulith.ApplicationModule(
        id = "agent",
        displayName = "AI 智能体",
        allowedDependencies = {"config :: api", "product :: api"})
package com.yuanyuan.agent;
