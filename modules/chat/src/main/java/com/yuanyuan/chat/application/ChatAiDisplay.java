package com.yuanyuan.chat.application;

import com.yuanyuan.chat.api.ChatAiApi;
import com.yuanyuan.chat.domain.ChatAiAvailability;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import org.springframework.stereotype.Component;

/** 展示用的 AI 可用状态：缓存 30 秒（预算要读库），页面每次加载都会问。路由不用这个。 */
@Component
class ChatAiDisplay implements ChatAiApi {

    private static final Duration TTL = Duration.ofSeconds(30);

    private final ChatAiAvailability ai;
    private final Clock clock;
    private boolean last;
    private Instant until = Instant.EPOCH;

    ChatAiDisplay(ChatAiAvailability ai, Clock clock) {
        this.ai = ai;
        this.clock = clock;
    }

    @Override
    public synchronized boolean available() {
        Instant now = clock.instant();
        if (!now.isBefore(until)) {
            last = ai.available();
            until = now.plus(TTL);
        }
        return last;
    }
}
