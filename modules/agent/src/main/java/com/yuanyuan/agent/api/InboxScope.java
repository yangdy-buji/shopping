package com.yuanyuan.agent.api;

import java.util.Set;

/**
 * 「待我处理」的可见与可处理范围（变更 5-#795，用户 2026-11-28 决定）：客服、客服主管有 {@code agent:inbox}、没有
 * {@code agent:inbox-all}，只看到并只能批准 / 驳回 / 撤销客服类条目；自营运营（{@code agent:inbox-all}）与管理员看全部。
 *
 * <p>客服类用白名单而不是技能的 AI 角色：同属 AI 角色 cs 的 {@code review.moderate}（评价审核，客服无 review:moderate）与
 * {@code dispute.evidence.prepare}（拒付证据，财务）不放给客服。新增客服类动作时在这里登记。
 */
public enum InboxScope {

    /** 全部条目。 */
    ALL,

    /** 只限客服类：{@code cs.*}（工单分类、工单回复）与 {@code review.reply}（评价回复）。 */
    CUSTOMER_SERVICE;

    /** 客服类动作编码的前缀。 */
    public static final String CS_PREFIX = "cs.";

    /** 前缀之外的客服类动作。 */
    public static final Set<String> CS_EXTRA_CODES = Set.of("review.reply");

    /** @param all 员工持有 {@code agent:inbox-all}（或 {@code *}） */
    public static InboxScope of(boolean all) {
        return all ? ALL : CUSTOMER_SERVICE;
    }

    public static boolean customerService(String actionCode) {
        return actionCode != null && (actionCode.startsWith(CS_PREFIX) || CS_EXTRA_CODES.contains(actionCode));
    }

    /** 该范围能否看到与处理这个动作的条目。 */
    public boolean covers(String actionCode) {
        return this == ALL || customerService(actionCode);
    }
}
