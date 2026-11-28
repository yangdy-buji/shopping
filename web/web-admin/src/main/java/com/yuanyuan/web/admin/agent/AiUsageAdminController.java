package com.yuanyuan.web.admin.agent;

import com.yuanyuan.agent.api.AiUsageApi;
import com.yuanyuan.agent.api.AiUsageApi.MonthOverview;
import com.yuanyuan.agent.api.AiUsageApi.RoleUsage;
import com.yuanyuan.common.web.auth.RequirePermission;
import com.yuanyuan.config.api.ConfigAdminApi;
import com.yuanyuan.user.api.Permissions;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.math.BigDecimal;
import java.util.List;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 管理后台「平台配置 → AI 花费」（变更 5-#795，用户 2026-11-28 决定）：只读显示本业务月 AI 已用金额、月度总预算与各角色子预算的已用与上限。
 * 数据来自 agent 的预算计量行（每次 AI 调用后按实际花费累加，与网关预检同一张表），不另做汇总。
 *
 * <p>权限：agent:policy（AI 配置的管理员）或 report:dashboard（经营指标：自营运营、财务看花费）任一即可；只读，不记审计。
 * 角色列表 = 已配子预算的角色（sys_config {@code agent.ai.role-budget.<角色>}）∪ 本月有花费的角色。
 */
@Tag(name = "admin-agent-ai-usage")
@RestController
@RequestMapping("/api/admin/v1/agent/ai-usage")
class AiUsageAdminController {

    static final String ROLE_BUDGET_PREFIX = "agent.ai.role-budget.";

    private final AiUsageApi usage;
    private final ConfigAdminApi config;

    AiUsageAdminController(AiUsageApi usage, ConfigAdminApi config) {
        this.usage = usage;
        this.config = config;
    }

    /**
     * @param month 业务月 yyyy-MM（America/Los_Angeles）
     * @param aiEnabled 开关 agent.ai 是否打开
     * @param spentUsd 本月合计已用（美元）
     * @param budgetUsd 月度总预算 agent.ai.monthly-budget-usd
     * @param exhausted 总预算已用完（新的 AI 调用会被拒）
     */
    record AgentAiUsage(
            String month,
            boolean aiEnabled,
            BigDecimal spentUsd,
            BigDecimal budgetUsd,
            boolean exhausted,
            List<AgentAiRoleUsage> roles) {

        static AgentAiUsage of(MonthOverview o) {
            return new AgentAiUsage(
                    o.month(),
                    o.aiEnabled(),
                    o.spentUsd(),
                    o.budgetUsd(),
                    o.exhausted(),
                    o.roles().stream().map(AgentAiRoleUsage::of).toList());
        }
    }

    /** @param limitUsd 角色子预算；没配为空（只受总预算约束） */
    record AgentAiRoleUsage(
            String role,
            BigDecimal spentUsd,
            @Schema(nullable = true) BigDecimal limitUsd,
            boolean exhausted) {

        static AgentAiRoleUsage of(RoleUsage u) {
            return new AgentAiRoleUsage(u.role(), u.spentUsd(), u.limitUsd(), u.exhausted());
        }
    }

    @Operation(operationId = "agentAiUsage", summary = "本业务月 AI 花费（只读）：合计已用、月度总预算、各角色子预算的已用与上限")
    @GetMapping
    @RequirePermission({Permissions.AGENT_POLICY, Permissions.REPORT_DASHBOARD})
    AgentAiUsage get() {
        List<String> configured = config.listConfigs().stream()
                .map(ConfigAdminApi.SysConfigView::key)
                .filter(k -> k.startsWith(ROLE_BUDGET_PREFIX) && k.length() > ROLE_BUDGET_PREFIX.length())
                .map(k -> k.substring(ROLE_BUDGET_PREFIX.length()))
                .toList();
        return AgentAiUsage.of(usage.overview(configured));
    }
}
