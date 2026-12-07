package com.yuanyuan.agent.application;

import com.yuanyuan.agent.infrastructure.AgentRepository;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * AI 月度预算（AI 自动化页「成本」：月度总预算与每个角色的子预算，超出即停；平台 SPI 计划 N1 步骤 4）。
 *
 * <ul>
 *   <li>预检：本月累计 + 本次预估 &gt; 上限即拒绝（TOTAL 与 ROLE:&lt;角色&gt; 各查一次；角色没配子预算不查）。上限每次现读 sys_config。
 *   <li>累加：调用后按实际花费条件更新（{@code WHERE version = ?}，冲突重读重试）；重试用完改用不带版本条件的原子累加兜底，
 *       花费不丢（变更 iteration-5 #837）。TOTAL 与 ROLE 两行都记（角色花费归集用）。
 *   <li>并发调用可能同时通过预检、合计略超上限（预检不加锁）；超出部分以一次调用的花费为限，下一次调用即被拒。
 * </ul>
 */
@Component
class AiBudget {

    private static final Logger log = LoggerFactory.getLogger(AiBudget.class);

    static final String TOTAL = "TOTAL";
    private static final int MAX_RETRIES = 8;

    private final AgentRepository repo;
    private final AgentAiSettings settings;
    private final Clock clock;

    AiBudget(AgentRepository repo, AgentAiSettings settings, Clock clock) {
        this.repo = repo;
        this.settings = settings;
        this.clock = clock;
    }

    static String roleScope(String role) {
        return "ROLE:" + role;
    }

    /** 超出的范围（TOTAL 或 ROLE:&lt;角色&gt;）；都没超为空。 */
    Optional<String> exceeded(String role, BigDecimal estimate) {
        String month = settings.month();
        if (over(month, TOTAL, settings.monthlyBudget(), estimate)) {
            return Optional.of(TOTAL);
        }
        Optional<BigDecimal> roleLimit = settings.roleBudget(role);
        if (roleLimit.isPresent() && over(month, roleScope(role), roleLimit.get(), estimate)) {
            return Optional.of(roleScope(role));
        }
        return Optional.empty();
    }

    private boolean over(String month, String scope, BigDecimal limit, BigDecimal estimate) {
        BigDecimal spent = repo.budget(month, scope)
                .map(AgentRepository.BudgetRow::spentUsd)
                .orElse(BigDecimal.ZERO);
        return spent.add(estimate).compareTo(limit) > 0;
    }

    /** 按实际花费累加（0 不记）。 */
    void add(String role, BigDecimal cost) {
        if (cost == null || cost.signum() <= 0) {
            return;
        }
        String month = settings.month();
        addTo(month, TOTAL, settings.monthlyBudget(), cost);
        addTo(month, roleScope(role), settings.roleBudget(role).orElse(BigDecimal.ZERO), cost);
    }

    private void addTo(String month, String scope, BigDecimal limit, BigDecimal cost) {
        LocalDateTime now = LocalDateTime.ofInstant(clock.instant(), ZoneOffset.UTC);
        repo.ensureBudget(month, scope, limit, now);
        for (int i = 0; i < MAX_RETRIES; i++) {
            int version = repo.budget(month, scope).orElseThrow().version();
            if (repo.addSpent(month, scope, cost, limit, version, now) == 1) {
                return;
            }
        }
        // 并发高时带版本的重试会用完：原来只记 ERROR、这笔花费不入账，预算被低估、上限形同虚设。
        // 改用不带版本条件的原子累加兜底（变更 iteration-5 #837）
        if (repo.addSpentAtomic(month, scope, cost, limit, now) == 0) {
            log.error("agent.ai budget {} {} row missing; cost {} not recorded", month, scope, cost);
        }
    }
}
