package com.yuanyuan.agent.application;

import com.yuanyuan.agent.api.AiAvailabilityApi;
import java.math.BigDecimal;
import org.springframework.stereotype.Component;

/** 与网关预检同一套预算判定；按一次最小花费估，正好用完也算没有。 */
@Component
class AiAvailabilityService implements AiAvailabilityApi {

    private static final BigDecimal SMALLEST_CALL = new BigDecimal("0.001");

    private final AgentAiSettings settings;
    private final AiBudget budget;

    AiAvailabilityService(AgentAiSettings settings, AiBudget budget) {
        this.settings = settings;
        this.budget = budget;
    }

    @Override
    public boolean available(String role) {
        return settings.enabled() && budget.exceeded(role, SMALLEST_CALL).isEmpty();
    }
}
