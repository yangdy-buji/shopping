package com.yuanyuan.agent.api;

/**
 * 动作网关（平台 SPI 计划 N2 步骤 3，AI 自动化页「智能体架构 → 组成」）：所有 AI 写操作的唯一入口。依次：开关 {@code agent.gateway} → 幂等 →
 * 规则校验（不过记 REJECTED，不进收件箱）→ 试运行 → 按「动作 × 业务身份」沿身份树取级别与限额 → 总开关 {@code agent.suggest-only}（一律 L0）
 * → 外部文本（不高于 L1）→ L0 只建议、L1 进收件箱待批准、L2 / L3 限额内执行（影子模式只记录）或超限额降为 L1。
 */
public interface ActionGatewayApi {

    /**
     * @throws com.yuanyuan.common.BizException AGT_GATEWAY_DISABLED（开关关闭）、AGT_ACTION_NOT_FOUND、COMMON_INVALID_ARGUMENT（幂等键或来源缺失）
     */
    ActionSubmitResult submit(ActionRequest request);

    /**
     * 开关 {@code agent.gateway} 是否打开（平台 SPI 计划 AGW）：业务模块据此把「经网关」的按钮置灰或提示，关闭时不得绕过网关直接执行。
     */
    boolean enabled();
}
