package com.yuanyuan.cs.domain;

import java.time.Instant;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;

/**
 * 超时升级与自动分派的判定（客服 §6，变更 iteration-5 #362–#364）。纯函数。
 * 升级规则：首次响应或解决截止已过（等待买家期间不算）→ 第 1 级；升级后再过 reEscalateAfter 仍未处理 → 下一级；策略没有下一级则不再升级。
 */
public final class SlaRules {

    public static final String FIRST_RESPONSE = "FIRST_RESPONSE";
    public static final String RESOLVE = "RESOLVE";

    private SlaRules() {}

    /** 策略的升级步骤。 */
    public record Step(int level, String notifyRole) {}

    /** 自动分派候选：lastAssignedAt 为空表示从未分派。 */
    public record Candidate(long staffId, Instant lastAssignedAt, long openCases) {}

    /**
     * @param online 在线（ONLINE 且心跳在窗口内）
     * @param skills 能处理的工单类型；为空表示全部
     */
    public record Agent(Candidate candidate, boolean online, java.util.Set<String> skills) {
        boolean skilled(String caseType) {
            return skills == null || skills.isEmpty() || skills.contains(caseType);
        }
    }

    /**
     * 分派候选（变更 iteration-5 #492）：在线且有技能 → 在线的任意坐席（没人会也先接住，比等到超时好）→ 没有。
     * 不要求在线时再退到全部成员中有技能的 → 全部成员。候选确定后仍按队列的分派方式挑一个。
     */
    public static List<Candidate> eligible(List<Agent> agents, String caseType, boolean requireOnline) {
        List<Agent> online = agents.stream().filter(Agent::online).toList();
        List<Agent> pool = online.isEmpty() && !requireOnline ? agents : online;
        List<Agent> skilled = pool.stream().filter(a -> a.skilled(caseType)).toList();
        return (skilled.isEmpty() ? pool : skilled)
                .stream().map(Agent::candidate).toList();
    }

    /** 高峰档：按倍数放宽时限（向上取整）。倍数不大于 1 或时限不是正数时不变。 */
    public static int peakMinutes(int minutes, java.math.BigDecimal multiplier) {
        if (minutes <= 0 || multiplier == null || multiplier.compareTo(java.math.BigDecimal.ONE) <= 0) {
            return minutes;
        }
        return multiplier
                .multiply(java.math.BigDecimal.valueOf(minutes))
                .setScale(0, java.math.RoundingMode.CEILING)
                .intValueExact();
    }

    /** 当前超时的是哪一项；未超时为空。首次响应优先。 */
    public static Optional<String> breach(Instant firstDue, Instant resolveDue, Instant pausedAt, Instant now) {
        if (pausedAt != null) {
            return Optional.empty();
        }
        if (firstDue != null && !firstDue.isAfter(now)) {
            return Optional.of(FIRST_RESPONSE);
        }
        if (resolveDue != null && !resolveDue.isAfter(now)) {
            return Optional.of(RESOLVE);
        }
        return Optional.empty();
    }

    public static Optional<Step> stepFor(int nextLevel, List<Step> steps) {
        return steps.stream().filter(s -> s.level() == nextLevel).findFirst();
    }

    /**
     * 选处理人：ROUND_ROBIN 取最久没分派的（从未分派的最先）；LEAST_LOAD 取未结工单最少的，相同时取最久没分派的；MANUAL 或无候选为空。
     */
    public static Optional<Long> pick(String mode, List<Candidate> candidates) {
        Comparator<Candidate> oldest = Comparator.comparing(
                        Candidate::lastAssignedAt, Comparator.nullsFirst(Comparator.<Instant>naturalOrder()))
                .thenComparing(Candidate::staffId);
        return switch (mode == null ? "MANUAL" : mode) {
            case "ROUND_ROBIN" -> candidates.stream().min(oldest).map(Candidate::staffId);
            case "LEAST_LOAD" ->
                candidates.stream()
                        .min(Comparator.comparingLong(Candidate::openCases).thenComparing(oldest))
                        .map(Candidate::staffId);
            default -> Optional.empty();
        };
    }
}
