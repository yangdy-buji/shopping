package com.yuanyuan.agent.api;

import java.math.BigDecimal;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 试运行结果：不改任何数据，给收件箱看「预期影响」，给动作网关算限额。
 *
 * @param target 动作对象（如 {@code product:123}），按对象的限额以它计数
 * @param summary 预期影响的一句话（不含个人信息），如 {@code "Old title" → "New title"}
 * @param details 预期影响的明细（前后值等），收件箱页面逐项显示
 * @param amount 本次涉及的金额（美元；不涉及金额为 0）
 * @param magnitude 本次的幅度（如调价百分比；不涉及为 0）
 */
public record DryRunResult(
        String target, String summary, Map<String, Object> details, BigDecimal amount, BigDecimal magnitude) {

    public DryRunResult {
        target = target == null ? "" : target;
        details = details == null ? Map.of() : java.util.Collections.unmodifiableMap(new LinkedHashMap<>(details));
        amount = amount == null ? BigDecimal.ZERO : amount;
        magnitude = magnitude == null ? BigDecimal.ZERO : magnitude;
    }
}
