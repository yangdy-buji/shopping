package com.yuanyuan.aftersale.domain;

import java.time.DayOfWeek;
import java.time.Duration;
import java.time.Instant;
import java.time.ZonedDateTime;
import java.util.List;
import java.util.Optional;

/**
 * 节点超时规则（aftersale_timeout_config）：按 (类型, 节点, 细分节点) 匹配，精确优先于 *；截止时间计算。
 * 细分节点 RECEIVED（到仓待验收）按工作日计：timeout_minutes / 1440 个工作日（America/Los_Angeles，跳过周六日）。
 */
public final class TimeoutRules {

    public static final String ANY = "*";
    public static final String RECEIVED = "RECEIVED";

    private TimeoutRules() {}

    /** 一条配置。 */
    public record Rule(String type, String node, String subNode, int minutes, String action) {}

    /** 匹配：类型与细分节点各自精确优先；同等精确度时细分节点优先于类型。 */
    public static Optional<Rule> match(List<Rule> rules, String type, String node, String subNode) {
        Rule best = null;
        int bestScore = -1;
        for (Rule r : rules) {
            if (!r.node().equals(node)) {
                continue;
            }
            boolean typeExact = r.type().equals(type);
            boolean subExact = r.subNode().equals(subNode);
            if (!typeExact && !ANY.equals(r.type())) {
                continue;
            }
            if (!subExact && !ANY.equals(r.subNode())) {
                continue;
            }
            int score = (subExact ? 2 : 0) + (typeExact ? 1 : 0);
            if (score > bestScore) {
                best = r;
                bestScore = score;
            }
        }
        return Optional.ofNullable(best);
    }

    public static Instant deadline(Rule r, Instant from) {
        if (RECEIVED.equals(r.subNode())) {
            return plusWorkingDays(from, Math.max(1, r.minutes() / 1440));
        }
        return from.plus(Duration.ofMinutes(r.minutes()));
    }

    /** 加 n 个工作日（周一至周五，洛杉矶时区），保留时刻。 */
    public static Instant plusWorkingDays(Instant from, int days) {
        ZonedDateTime t = from.atZone(ReturnPolicyEngine.BUSINESS_ZONE);
        int added = 0;
        while (added < days) {
            t = t.plusDays(1);
            DayOfWeek d = t.getDayOfWeek();
            if (d != DayOfWeek.SATURDAY && d != DayOfWeek.SUNDAY) {
                added++;
            }
        }
        return t.toInstant();
    }
}
