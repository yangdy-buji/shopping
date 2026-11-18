/**
 * AI 模型能力契约（平台 SPI 计划 N1；AI 自动化页「智能体架构 → 组成」「成本」，评审页模块命名表 {@code channel-ai} →
 * {@code shop-spi-ai} + {@code shop-plugin-ai-claude}）。入口 {@link com.yuanyuan.spi.ai.AiModelProvider}：单次补全与可选的批量端口。
 *
 * <p>预算、单价、个人信息守卫与审计在平台侧（agent 模块的 {@code AiModelGateway}），包只负责把标准请求翻译成提供方的接口并回报用量。
 */
package com.yuanyuan.spi.ai;
