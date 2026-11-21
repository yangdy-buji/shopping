package com.yuanyuan.agent.application;

import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.stereotype.Component;

/**
 * 影子模式的对比记录（AI 自动化页「升级与降级 → 影子模式」）：升到 L2 之前按 L2 的逻辑试跑，只记「如果自动执行会做什么」，与人的实际决定逐条对比。
 * 人未修改就批准 = 一致（AGREE）；修改后批准或驳回 = 不一致（DISAGREE）。结果写在动作记录 {@code shadow_decision}，并计指标
 * {@code shop.agent.shadow_decision{action, result}}，供升级判断（AI2）。
 */
@Component
class ShadowRecorder {

    static final String AGREE = "AGREE";
    static final String DISAGREE = "DISAGREE";

    private final MeterRegistry meters;

    ShadowRecorder(MeterRegistry meters) {
        this.meters = meters;
    }

    /**
     * @param runStatus 动作记录当前状态；不是影子记录（SHADOWED）返回 {@code null}
     * @param approvedWithoutEdit 人未修改就批准
     */
    String decide(String actionCode, String runStatus, boolean approvedWithoutEdit) {
        if (!"SHADOWED".equals(runStatus)) {
            return null;
        }
        String result = approvedWithoutEdit ? AGREE : DISAGREE;
        meters.counter("shop.agent.shadow_decision", "action", actionCode, "result", result)
                .increment();
        return result;
    }
}
