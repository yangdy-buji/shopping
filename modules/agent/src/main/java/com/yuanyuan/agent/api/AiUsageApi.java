package com.yuanyuan.agent.api;

import java.math.BigDecimal;

/** AI 花费的只读查询（后台报表与告警；B2B 步 4 b2b-#35）。 */
public interface AiUsageApi {

    /** 该角色本业务月（America/Los_Angeles）的花费；没有花费过为 0。 */
    MonthUsage month(String role);

    /**
     * @param month yyyy-MM
     * @param limitUsd 角色子预算；没配为 null
     * @param exhausted 总预算或该角色的子预算已用完（与网关预检同一套判定）
     * @param exhaustedScope {@code TOTAL} 或 {@code ROLE:<角色>}；没用完为 null
     */
    record MonthUsage(
            String month, BigDecimal spentUsd, BigDecimal limitUsd, boolean exhausted, String exhaustedScope) {}
}
