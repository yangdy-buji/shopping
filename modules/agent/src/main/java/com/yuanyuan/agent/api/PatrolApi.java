package com.yuanyuan.agent.api;

import java.util.List;

/**
 * 主动巡检（平台 SPI 计划 AI1 第二批步骤 5，设计变更 platform-spi #584 起）：每天站点业务日时区 06:40 跑一组规则，发现的问题连同建议动作进收件箱
 * （动作 {@code patrol.finding}，L0 只建议）。调用方 web-admin（审计由调用方记）。
 */
public interface PatrolApi {

    /** 规则与开关（没配置过的按启用）。 */
    List<PatrolRuleView> rules();

    /** 启用或停用一条规则。 @throws com.yuanyuan.common.BizException AGT_PATROL_RULE_NOT_FOUND */
    PatrolRuleView setRuleEnabled(String ruleCode, boolean enabled, long operatorId);

    /** 立刻跑一轮（开关 {@code agent.patrol} 关闭时什么都不做，{@code ran = false}）。 */
    PatrolRun runNow();

    /**
     * 把一条巡检建议转为对应动作：以建议的预填输入提交建议动作（来源 {@code USER:<员工 id>}，按该动作的策略级别处理，L1 即进「待我处理」），
     * 并把这条建议标为已处理（驳回原因 OTHER，说明「已转为动作」）。
     *
     * @throws com.yuanyuan.common.BizException AGT_INBOX_ITEM_NOT_FOUND、AGT_INBOX_ALREADY_DECIDED、AGT_PATROL_NO_SUGGESTED_ACTION
     */
    ActionSubmitResult convert(long inboxItemId, long operatorId);

    /**
     * @param family TRAFFIC / MARGIN / STOCK / OVERDUE / AFTERSALE / SPEND
     */
    record PatrolRuleView(String code, String name, String family, boolean enabled) {}

    /**
     * @param ran 是否跑了（开关关闭为 false）
     * @param findings 规则给出的发现数
     * @param submitted 新进收件箱的条数（7 天内报过的不重复）
     * @param failedRules 出错跳过的规则
     */
    record PatrolRun(boolean ran, int findings, int submitted, List<String> failedRules) {}
}
