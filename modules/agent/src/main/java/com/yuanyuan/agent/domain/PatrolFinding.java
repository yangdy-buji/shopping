package com.yuanyuan.agent.domain;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 一条巡检发现（平台 SPI 计划 AI1 第二批步骤 5；AI 自动化页「主动巡检」）：数字全部来自各模块接口，由代码判定是否异常；AI 只写一句话摘要。
 *
 * @param rule 规则编码（如 SHIP_OVERDUE）
 * @param target 对象（如 {@code order:<订单号>}、{@code offer:<id>}），同一规则同一对象 7 天内不重复进收件箱
 * @param title 一句话标题（代码生成，不含个人信息）
 * @param facts 事实（键 → 已格式化的值），收件箱逐项显示，也是 AI 摘要唯一可用的数字来源
 * @param suggestedAction 建议动作编码（没有为空：只提示人去处理）
 * @param suggestedInput 建议动作的预填输入（JSON 对象的键值；没有为空）
 */
public record PatrolFinding(
        String rule,
        String target,
        String title,
        Map<String, String> facts,
        String suggestedAction,
        Map<String, Object> suggestedInput) {

    public PatrolFinding {
        facts = facts == null ? Map.of() : java.util.Collections.unmodifiableMap(new LinkedHashMap<>(facts));
        suggestedInput = suggestedInput == null
                ? null
                : java.util.Collections.unmodifiableMap(new LinkedHashMap<>(suggestedInput));
    }
}
