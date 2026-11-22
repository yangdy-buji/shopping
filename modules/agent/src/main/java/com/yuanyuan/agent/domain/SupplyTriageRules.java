package com.yuanyuan.agent.domain;

import java.util.LinkedHashSet;
import java.util.Set;

/**
 * 供应链异常工单哪些类型可以由 AI 建议「重试」「换源」（平台 SPI 计划 AI1 第二批；AI 自动化页「涉及退款的始终转人」）：需人工的采购单（NEEDS_ACTION）
 * 两者都可以；收件失败（INBOX_FAILED）只重试；超出最高价（PRICE_ABOVE_MAX）只换源。付款失败、待充值、成本暂停、拦截取消等涉及钱或要人给结果的类型一律不生成。
 */
public final class SupplyTriageRules {

    public static final Set<String> RETRY_TYPES = Set.of("NEEDS_ACTION", "INBOX_FAILED");
    public static final Set<String> SWITCH_TYPES = Set.of("NEEDS_ACTION", "PRICE_ABOVE_MAX");

    private SupplyTriageRules() {}

    /** 该类型允许的处理（RETRY / SWITCH_SOURCE），空 = 不由 AI 分诊。 */
    public static Set<String> allowed(String type) {
        Set<String> out = new LinkedHashSet<>();
        if (RETRY_TYPES.contains(type)) {
            out.add("RETRY");
        }
        if (SWITCH_TYPES.contains(type)) {
            out.add("SWITCH_SOURCE");
        }
        return out;
    }
}
