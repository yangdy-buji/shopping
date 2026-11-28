package com.yuanyuan.agent.api;

import java.math.BigDecimal;
import java.util.Collection;
import java.util.List;

/** AI 花费的只读查询（后台报表与告警；B2B 步 4 b2b-#36）。 */
public interface AiUsageApi {

    /** 该角色本业务月（America/Los_Angeles）的花费；没有花费过为 0。 */
    MonthUsage month(String role);

    /**
     * 本业务月总览（后台「平台配置 → AI 花费」只读页，变更 5-#795）：读预算计量行（{@code agt_ai_budget_month}，每次调用后按实际花费累加的那张表），
     * 上限取当前配置（{@code agent.ai.monthly-budget-usd}、{@code agent.ai.role-budget.<角色>}），是否用完与网关预检同一套判定。
     *
     * @param roles 另外要列出的角色（如已配子预算、本月还没花费的角色）；本月有花费的角色总会列出
     */
    MonthOverview overview(Collection<String> roles);

    /**
     * @param month yyyy-MM
     * @param limitUsd 角色子预算；没配为 null
     * @param exhausted 总预算或该角色的子预算已用完（与网关预检同一套判定）
     * @param exhaustedScope {@code TOTAL} 或 {@code ROLE:<角色>}；没用完为 null
     */
    record MonthUsage(
            String month, BigDecimal spentUsd, BigDecimal limitUsd, boolean exhausted, String exhaustedScope) {}

    /**
     * @param month 业务月 yyyy-MM（洛杉矶时区）
     * @param aiEnabled 开关 {@code agent.ai} 是否打开
     * @param spentUsd 本月全部角色合计已用
     * @param budgetUsd 月度总预算
     * @param exhausted 总预算已用完（再小的调用也会被拒）
     * @param roles 按角色名排序
     */
    record MonthOverview(
            String month,
            boolean aiEnabled,
            BigDecimal spentUsd,
            BigDecimal budgetUsd,
            boolean exhausted,
            List<RoleUsage> roles) {}

    /**
     * @param limitUsd 子预算；没配为 null（只受总预算约束）
     * @param exhausted 该角色的子预算已用完
     */
    record RoleUsage(String role, BigDecimal spentUsd, BigDecimal limitUsd, boolean exhausted) {}
}
