package com.yuanyuan.chat.application;

import com.yuanyuan.agent.api.AiUsageApi;
import com.yuanyuan.chat.api.ChatAiAdminApi;
import com.yuanyuan.chat.api.ChatError;
import com.yuanyuan.chat.api.ChatKnowledgeSource;
import com.yuanyuan.chat.api.ChatKnowledgeSource.Knowledge;
import com.yuanyuan.chat.api.ChatSender;
import com.yuanyuan.chat.api.ChatSessionStatus;
import com.yuanyuan.chat.application.ChatAiBreaker.Use;
import com.yuanyuan.chat.domain.ChatAiAvailability;
import com.yuanyuan.chat.infrastructure.ChatMessageRepository;
import com.yuanyuan.chat.infrastructure.ChatMessageRepository.EventRow;
import com.yuanyuan.chat.infrastructure.ChatSessionRepository;
import com.yuanyuan.chat.infrastructure.ChatSessionRow;
import com.yuanyuan.common.BizException;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.List;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;

/** 后台看的 AI 状态；判定与路由用的同一套（{@link ChatAiAvailability} 与会话、访客轮数），这里只是说清是哪一条。 */
@Service
class ChatAiAdmin implements ChatAiAdminApi {

    /** 系统提示超过它就改成先检索再回答（设计 22-B2B 贸易站 §7.4）。 */
    static final int PROMPT_LIMIT = 60_000;

    private static final Duration SAME_ROUND = Duration.ofSeconds(5);

    private final ChatSessionRepository sessions;
    private final ChatMessageRepository messages;
    private final ChatSettings settings;
    private final ChatAiAvailability ai;
    private final ChatAiBreaker breaker;
    private final AiUsageApi usage;
    private final ObjectProvider<ChatKnowledgeSource> knowledge;
    private final ChatTime time;

    ChatAiAdmin(
            ChatSessionRepository sessions,
            ChatMessageRepository messages,
            ChatSettings settings,
            ChatAiAvailability ai,
            ChatAiBreaker breaker,
            AiUsageApi usage,
            ObjectProvider<ChatKnowledgeSource> knowledge,
            ChatTime time) {
        this.sessions = sessions;
        this.messages = messages;
        this.settings = settings;
        this.ai = ai;
        this.breaker = breaker;
        this.usage = usage;
        this.knowledge = knowledge;
        this.time = time;
    }

    @Override
    public SessionAi sessionAi(long sessionId) {
        ChatSessionRow r = sessions.find(sessionId)
                .filter(x -> x.anonymizedAt == null)
                .orElseThrow(() -> new BizException(ChatError.CHAT_NOT_FOUND));
        String reason = null;
        String cause = null;
        LocalDateTime at = null;
        EventRow previous = null;
        for (EventRow e : messages.events(sessionId)) {
            if ("STATUS".equals(e.type())
                    && ChatSessionStatus.AI_ACTIVE.name().equals(e.fromStatus())
                    && !ChatSessionStatus.CLOSED.name().equals(e.toStatus())) {
                reason = e.reason();
                at = e.createdAt();
                cause = sameRound(previous, e) ? previous.reason() : null;
            }
            previous = e;
        }
        return new SessionAi(off(r), reason, cause, ChatTime.instant(at));
    }

    /** AI 那一轮的去向与转出在同一个事务里先后写；隔得久的、坐席或买家转出的不是一回事。 */
    private static boolean sameRound(EventRow previous, EventRow moved) {
        return previous != null
                && "AI".equals(previous.type())
                && !ChatSender.AGENT.name().equals(moved.actorType())
                && !ChatSender.BUYER.name().equals(moved.actorType())
                && Duration.between(previous.createdAt(), moved.createdAt()).compareTo(SAME_ROUND) <= 0;
    }

    private AiOff off(ChatSessionRow r) {
        LocalDateTime now = time.now();
        if (r.aiTurns >= settings.aiSessionTurns()) {
            return AiOff.SESSION_LIMIT;
        }
        if (r.aiBlockedUntil != null && r.aiBlockedUntil.isAfter(now)) {
            return AiOff.VISITOR_LIMIT;
        }
        if (ai.available()) {
            return null;
        }
        if (settings.aiOn() && usage.month(ChatAiCalls.ROLE).exhausted()) {
            return AiOff.BUDGET;
        }
        return settings.aiOn() && (breaker.open(Use.REPLY) || breaker.open(Use.REVIEW))
                ? AiOff.DEGRADED
                : AiOff.DISABLED;
    }

    @Override
    public PromptSize promptSize() {
        ChatKnowledgeSource source = knowledge.getIfAvailable();
        Knowledge k = source == null ? new Knowledge("", List.of(), List.of()) : source.load();
        ChatCatalogPrompt p = new ChatCatalogPrompt(k);
        return new PromptSize(
                tokens(ChatPrompts.replyInstructions()),
                tokens(p.catalog()),
                tokens(p.kb()),
                PROMPT_LIMIT,
                k.items().size(),
                k.articles().size());
    }

    static int tokens(String text) {
        long ascii = text.chars().filter(c -> c < 128).count();
        return (int) ((ascii + 3) / 4 + (text.codePointCount(0, text.length()) - ascii));
    }
}
