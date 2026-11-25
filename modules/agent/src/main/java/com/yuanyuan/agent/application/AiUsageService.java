package com.yuanyuan.agent.application;

import com.yuanyuan.agent.api.AiUsageApi;
import com.yuanyuan.agent.infrastructure.AgentRepository;
import java.math.BigDecimal;
import java.util.Optional;
import org.springframework.stereotype.Component;

/** 从预算行读花费，不汇总调用审计。 */
@Component
class AiUsageService implements AiUsageApi {

    private final AgentRepository repo;
    private final AgentAiSettings settings;
    private final AiBudget budget;

    AiUsageService(AgentRepository repo, AgentAiSettings settings, AiBudget budget) {
        this.repo = repo;
        this.settings = settings;
        this.budget = budget;
    }

    @Override
    public MonthUsage month(String role) {
        String month = settings.month();
        BigDecimal spent = repo.budget(month, AiBudget.roleScope(role))
                .map(AgentRepository.BudgetRow::spentUsd)
                .orElse(BigDecimal.ZERO);
        Optional<String> exhausted = budget.exceeded(role, AiAvailabilityService.SMALLEST_CALL);
        return new MonthUsage(
                month, spent, settings.roleBudget(role).orElse(null), exhausted.isPresent(), exhausted.orElse(null));
    }
}
