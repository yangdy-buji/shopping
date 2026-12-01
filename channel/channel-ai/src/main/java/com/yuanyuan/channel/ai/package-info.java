/**
 * AI 模型渠道：经 Pandora RPC 调 Octopus 的通用补全端口（变更 ao-#1）。只被 agent 模块的 AI 网关使用（ArchUnit），预算、个人信息守卫与审计仍在网关。
 * 设计：方案 {@code docs/plans/ai-octopus-centralization.md}；AI 自动化页「智能体架构 → 组成」。
 */
@org.springframework.modulith.ApplicationModule(
        id = "channel-ai",
        displayName = "AI 模型渠道（Octopus）",
        allowedDependencies = {})
package com.yuanyuan.channel.ai;
