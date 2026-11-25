package com.yuanyuan.chat.application;

import com.yuanyuan.agent.api.AiUsageApi;
import com.yuanyuan.agent.api.AiUsageApi.MonthUsage;
import com.yuanyuan.chat.infrastructure.ChatSessionRepository;
import com.yuanyuan.chat.infrastructure.ChatSessionRepository.PendingRow;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * 看护（随 {@code chat.route} 跑）：待处理的会话超过 30 分钟没人处理、AI 预算用完，各打一条 ERROR 供日志告警（限频 10 分钟，规则窗口 15 分钟，
 * 两边一起改）。预算用完后路由不再调 AI，失败计数里看不到，所以按预算行判断。
 */
@Component
class ChatWatch {

    private static final Logger log = LoggerFactory.getLogger(ChatWatch.class);

    static final Duration PENDING_LIMIT = Duration.ofMinutes(30);
    private static final Duration CHECK_EVERY = Duration.ofMinutes(1);
    private static final Duration REPEAT = Duration.ofMinutes(10);

    private final ChatSessionRepository sessions;
    private final ChatSettings settings;
    private final AiUsageApi usage;
    private final ChatTime time;
    private final Clock clock;
    private Instant nextCheck = Instant.EPOCH;
    private Instant nextPending = Instant.EPOCH;
    private Instant nextBudget = Instant.EPOCH;

    ChatWatch(ChatSessionRepository sessions, ChatSettings settings, AiUsageApi usage, ChatTime time, Clock clock) {
        this.sessions = sessions;
        this.settings = settings;
        this.usage = usage;
        this.time = time;
        this.clock = clock;
    }

    /** 出错不影响路由。 */
    void runOnce() {
        Instant now = clock.instant();
        if (now.isBefore(nextCheck)) {
            return;
        }
        nextCheck = now.plus(CHECK_EVERY);
        try {
            pending(now);
            budget(now);
        } catch (RuntimeException e) {
            log.warn("chat watch failed: {}", e.getClass().getName());
        }
    }

    private void pending(Instant now) {
        LocalDateTime at = time.now();
        PendingRow p = sessions.pendingSince(at.minus(PENDING_LIMIT));
        if (p.sessions() > 0 && !now.isBefore(nextPending)) {
            nextPending = now.plus(REPEAT);
            log.error(
                    "CHAT_FOLLOWUP_OVERDUE {} chat session(s) waiting for follow-up over {} minutes, oldest {} minutes",
                    p.sessions(),
                    PENDING_LIMIT.toMinutes(),
                    Duration.between(p.oldest(), at).toMinutes());
        }
    }

    private void budget(Instant now) {
        if (!settings.aiOn() || now.isBefore(nextBudget)) {
            return;
        }
        MonthUsage u = usage.month(ChatAiCalls.ROLE);
        if (u.exhausted()) {
            nextBudget = now.plus(REPEAT);
            log.error(
                    "CHAT_AI_BUDGET_EXHAUSTED {} is used up for {}, chat AI and translation are off",
                    u.exhaustedScope(),
                    u.month());
        }
    }
}
