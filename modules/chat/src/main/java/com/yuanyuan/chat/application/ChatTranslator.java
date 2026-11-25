package com.yuanyuan.chat.application;

import com.yuanyuan.agent.api.AiCallResult;
import com.yuanyuan.chat.application.ChatAiCalls.AiFailed;
import com.yuanyuan.chat.application.ChatAiCalls.Deadline;
import com.yuanyuan.chat.application.ChatAiCalls.Lane;
import com.yuanyuan.chat.domain.ChatLanguages;
import com.yuanyuan.chat.domain.ChatPiiScrubber;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;

/** 翻译一段聊天文字（技能 chat-translate，LIGHT，带术语表）：联系方式先换占位符、译后还原；译不成返回空，调用方显示原文并标注。 */
@Component
class ChatTranslator {

    private static final Logger log = LoggerFactory.getLogger(ChatTranslator.class);

    /** 译文最多是原文的这么多倍（加一个底数）：防止模型不翻译而是作答。 */
    private static final int MAX_GROWTH = 6;

    private static final int GROWTH_BASE = 200;

    private final ChatAiCalls calls;

    ChatTranslator(ChatAiCalls calls) {
        this.calls = calls;
    }

    /** @param target 语言代码（en、zh、es …） */
    Optional<String> translate(String text, String target, Lane lane, Deadline deadline) {
        ChatPiiScrubber pii = new ChatPiiScrubber();
        String source = pii.scrub(text);
        AiCallResult r;
        try {
            r = calls.call(
                    lane, ChatPrompts.translate(ChatPrompts.escape(source), ChatLanguages.name(target)), deadline);
        } catch (AiFailed e) {
            log.info("chat translation not available: {}", e.failure());
            return Optional.empty();
        }
        if (!r.ok()) {
            log.info("chat translation unusable: {} call={}", r.outcome(), r.callId());
            return Optional.empty();
        }
        JsonNode node = ChatViews.JSON.readTree(r.text());
        String out = ChatPrompts.unescape(node.path("translation").asString("")).strip();
        if (out.isEmpty()
                || out.length() > source.length() * MAX_GROWTH + GROWTH_BASE
                || !ChatPiiScrubber.samePlaceholders(source, out)) {
            log.info("chat translation rejected, call={}", r.callId());
            return Optional.empty();
        }
        return Optional.of(pii.restore(out));
    }
}
