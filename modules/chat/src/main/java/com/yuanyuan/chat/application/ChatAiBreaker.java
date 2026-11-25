package com.yuanyuan.chat.application;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.EnumMap;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * AI 的熔断（每实例，回答、复核、翻译各计）：连续失败 5 次停 2 分钟，期间回答按 AI 不可用路由（回答、复核任一停了都算）、翻译直接标失败不再等；到点放行，再失败一次立即再停。
 * 打开时打 ERROR {@code CHAT_AI_DEGRADED}（告警规则 shop-chat-ai-degraded）。只算服务商出错、超时、输出不合法；没排到名额、预算、开关、个人信息拦截、
 * 拒答、复核判定不通过不算。
 */
@Component
class ChatAiBreaker {

    private static final Logger log = LoggerFactory.getLogger(ChatAiBreaker.class);

    static final int THRESHOLD = 5;
    static final Duration OPEN_FOR = Duration.ofMinutes(2);

    enum Use {
        REPLY,
        REVIEW,
        TRANSLATE
    }

    private static final class State {
        int failures;
        Instant openUntil = Instant.EPOCH;
    }

    private final Clock clock;
    private final Map<Use, State> states = new EnumMap<>(Use.class);

    ChatAiBreaker(Clock clock) {
        this.clock = clock;
        for (Use u : Use.values()) {
            states.put(u, new State());
        }
    }

    synchronized boolean open(Use use) {
        return clock.instant().isBefore(states.get(use).openUntil);
    }

    synchronized void success(Use use) {
        State s = states.get(use);
        s.failures = 0;
        s.openUntil = Instant.EPOCH;
    }

    synchronized void failure(Use use, String cause) {
        State s = states.get(use);
        s.failures = Math.min(s.failures + 1, THRESHOLD);
        if (s.failures >= THRESHOLD && !open(use)) {
            s.openUntil = clock.instant().plus(OPEN_FOR);
            log.error(
                    "CHAT_AI_DEGRADED chat ai {} stopped for {}s after consecutive failures, last={}",
                    use,
                    OPEN_FOR.toSeconds(),
                    cause);
        }
    }
}
