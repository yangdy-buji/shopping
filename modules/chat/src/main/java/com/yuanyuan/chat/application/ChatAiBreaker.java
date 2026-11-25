package com.yuanyuan.chat.application;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * AI 接待的熔断（每实例）：连续失败 5 次停 2 分钟，期间按 AI 不可用路由；到点放行，再失败一次立即再停。打开时打 ERROR
 * {@code CHAT_AI_DEGRADED}（告警规则 shop-chat-ai-degraded）。只算服务商出错、超时、输出连续不合法；预算、开关、个人信息拦截、拒答不算。
 */
@Component
class ChatAiBreaker {

    private static final Logger log = LoggerFactory.getLogger(ChatAiBreaker.class);

    static final int THRESHOLD = 5;
    static final Duration OPEN_FOR = Duration.ofMinutes(2);

    private final Clock clock;
    private int failures;
    private Instant openUntil = Instant.EPOCH;

    ChatAiBreaker(Clock clock) {
        this.clock = clock;
    }

    synchronized boolean open() {
        return clock.instant().isBefore(openUntil);
    }

    synchronized void success() {
        failures = 0;
        openUntil = Instant.EPOCH;
    }

    synchronized void failure(String cause) {
        failures = Math.min(failures + 1, THRESHOLD);
        if (failures >= THRESHOLD && !open()) {
            openUntil = clock.instant().plus(OPEN_FOR);
            log.error(
                    "CHAT_AI_DEGRADED chat ai stopped for {}s after consecutive failures, last={}",
                    OPEN_FOR.toSeconds(),
                    cause);
        }
    }
}
