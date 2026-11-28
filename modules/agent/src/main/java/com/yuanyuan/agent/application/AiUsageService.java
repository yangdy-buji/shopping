package com.yuanyuan.agent.application;

import com.yuanyuan.agent.api.AiUsageApi;
import com.yuanyuan.agent.infrastructure.AgentRepository;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeSet;
import org.springframework.stereotype.Component;

/** 从预算行读花费，不汇总调用审计。 */
@Component
class AiUsageService implements AiUsageApi {

    private static final String ROLE_PREFIX = "ROLE:";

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

    @Override
    public MonthOverview overview(Collection<String> roles) {
        String month = settings.month();
        Map<String, BigDecimal> rows = repo.budgets(month);
        TreeSet<String> names = new TreeSet<>();
        if (roles != null) {
            roles.stream()
                    .filter(r -> r != null && !r.isBlank())
                    .map(String::strip)
                    .forEach(names::add);
        }
        rows.keySet().stream()
                .filter(s -> s.startsWith(ROLE_PREFIX))
                .map(s -> s.substring(ROLE_PREFIX.length()))
                .forEach(names::add);
        List<RoleUsage> out = new ArrayList<>();
        for (String role : names) {
            BigDecimal spent = rows.getOrDefault(AiBudget.roleScope(role), BigDecimal.ZERO);
            BigDecimal limit = settings.roleBudget(role).orElse(null);
            out.add(new RoleUsage(role, spent, limit, limit != null && over(spent, limit)));
        }
        BigDecimal total = rows.getOrDefault(AiBudget.TOTAL, BigDecimal.ZERO);
        BigDecimal monthly = settings.monthlyBudget();
        return new MonthOverview(month, settings.enabled(), total, monthly, over(total, monthly), List.copyOf(out));
    }

    /** 与预检同一判定：已用 + 最小一次调用 &gt; 上限即用完。 */
    private static boolean over(BigDecimal spent, BigDecimal limit) {
        return spent.add(AiAvailabilityService.SMALLEST_CALL).compareTo(limit) > 0;
    }
}
