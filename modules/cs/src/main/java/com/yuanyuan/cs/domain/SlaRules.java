package com.yuanyuan.cs.domain;

import java.time.Duration;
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

    /** 是否到了下一次升级：第 0 级一超时就升；已升过的等够间隔。 */
    public static boolean dueForNext(int level, Instant lastEscalatedAt, Duration reEscalateAfter, Instant now) {
        return level == 0
                || lastEscalatedAt == null
                || !lastEscalatedAt.plus(reEscalateAfter).isAfter(now);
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
