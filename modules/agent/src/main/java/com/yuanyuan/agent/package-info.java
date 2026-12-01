/**
 * AI 智能体底座（平台 SPI 计划 N1 起）。N1：AI 模型网关 {@code AiModelGateway}——平台唯一的 AI 调用入口（开关 {@code agent.ai}、月预算与角色子预算、
 * 提示词版本、个人信息守卫、审计、结构化输出校验、批量）。N2：动作网关 {@code ActionGateway}（动作 × 业务身份的级别与限额、幂等、试运行、回滚句柄、
 * 影子模式、总开关）与收件箱 {@code AgentInboxService}；示例动作改商品标题经 product :: api。设计分页：21-AI 驱动的全链路自动化「组成」「护栏」「成本」；
 * 20-子系统联通性评审 A9 与模块命名表。AI 模型经 SPI（契约 shop-spi-ai）调用，接入包不在平台 classpath。config :: api 取业务身份树（策略沿树继承）。
 * G1：公共素材库 {@code AssetApi}（来源与授权范围）与内容红线检查器 {@code ContentGuardApi}（经 product :: api 复用合规规则库）；
 * 货源图片经事件 {@code SourceProductImported} 登记（supply 不依赖 agent）。设计分页：19-引流与流量分析「AI 内容生成」、20 评审页 A8。
 * N3：只读工具目录 {@code ReadToolRegistry}（订单、商品、库存、工单、报表，只经 trade / product / inventory / cs / report 的 api，出口统一脱敏）与
 * 每日经营摘要邮件 {@code DailyDigestJob}（数字经 report、inventory、supply 的 api 与本模块的收件箱 / 动作记录，经 notification :: api 发送，
 * 收件人经 user :: api 取持有 agent:inbox-all 的员工，变更 5-#795）。设计分页：21「组成」「护栏」「财务与运维」。
 * AI 模型经 Octopus（变更 ao-#1）：身份的 AI 绑定为 octopus 时网关经 channel-ai :: api 调用，其余照旧经 SPI 接入包。
 * AI1：第一批 AI 动作与主动巡检；对账差异说明读 payment :: api，巡检读 aftersale、analytics 的只读接口（设计变更 platform-spi #560 起）。
 */
@org.springframework.modulith.ApplicationModule(
        id = "agent",
        displayName = "AI 智能体",
        allowedDependencies = {
            "config :: api",
            "product :: api",
            "trade :: api",
            "inventory :: api",
            "cs :: api",
            "report :: api",
            "supply :: api",
            "notification :: api",
            "user :: api",
            "payment :: api",
            "aftersale :: api",
            "analytics :: api",
            "channel-ai :: api"
        })
package com.yuanyuan.agent;
