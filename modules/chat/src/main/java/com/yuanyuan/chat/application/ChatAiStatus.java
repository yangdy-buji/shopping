package com.yuanyuan.chat.application;

import com.yuanyuan.agent.api.AiAvailabilityApi;
import com.yuanyuan.chat.application.ChatAiBreaker.Use;
import com.yuanyuan.chat.domain.ChatAiAvailability;
import org.springframework.stereotype.Component;

/** AI 现在能不能接待：chat.ai 开、agent.suggest-only 关、agent.ai 开且预算没用完、回答与复核的熔断都没打开（复核是必经的，停了就等于答不了）。 */
@Component
class ChatAiStatus implements ChatAiAvailability {

    private final ChatSettings settings;
    private final ChatAiBreaker breaker;
    private final AiAvailabilityApi agent;

    ChatAiStatus(ChatSettings settings, ChatAiBreaker breaker, AiAvailabilityApi agent) {
        this.settings = settings;
        this.breaker = breaker;
        this.agent = agent;
    }

    @Override
    public boolean available() {
        return settings.aiOn()
                && !breaker.open(Use.REPLY)
                && !breaker.open(Use.REVIEW)
                && agent.available(ChatAiCalls.ROLE);
    }
}
