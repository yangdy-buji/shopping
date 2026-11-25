package com.yuanyuan.chat.application;

import com.yuanyuan.chat.api.ChatAgentSessionView;
import com.yuanyuan.chat.api.ChatFollowupReason;
import com.yuanyuan.chat.api.ChatMessageView;
import com.yuanyuan.chat.api.ChatMessageView.Citation;
import com.yuanyuan.chat.api.ChatSender;
import com.yuanyuan.chat.api.ChatSessionStatus;
import com.yuanyuan.chat.api.ChatSessionView;
import com.yuanyuan.chat.api.ChatSystemCode;
import com.yuanyuan.chat.infrastructure.ChatMessageRepository.MessageRow;
import com.yuanyuan.chat.infrastructure.ChatSessionRow;
import com.yuanyuan.common.i18n.ShopMessages;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.springframework.stereotype.Component;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.json.JsonMapper;

/** 库里的行转成对外的视图；系统消息在这里渲染。 */
@Component
class ChatViews {

    /** 买家这么久没有心跳算离线（连接每 30 秒、轮询每 5 秒记一次）。 */
    static final Duration BUYER_ONLINE = Duration.ofSeconds(60);

    static final JsonMapper JSON = JsonMapper.builder()
            .disable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
            .build();

    private final ChatSecrets secrets;
    private final ShopMessages messages;

    ChatViews(ChatSecrets secrets, ShopMessages messages) {
        this.secrets = secrets;
        this.messages = messages;
    }

    ChatSessionView buyer(ChatSessionRow r) {
        ChatSessionStatus status = ChatSessionStatus.valueOf(r.status);
        boolean card = !r.contactSubmitted
                && status != ChatSessionStatus.CLOSED
                && status != ChatSessionStatus.HUMAN_ACTIVE
                && r.cardRound != null
                && r.cardRound == r.buyerMsgCount;
        return new ChatSessionView(
                r.id,
                status,
                r.language,
                status == ChatSessionStatus.AI_ACTIVE && r.unanswered(),
                status == ChatSessionStatus.HUMAN_ACTIVE ? r.agentName : null,
                r.contactSubmitted,
                card,
                r.lastSeq,
                status == ChatSessionStatus.CLOSED ? ChatTime.instant(r.reopenUntil) : null);
    }

    ChatAgentSessionView agent(ChatSessionRow r, LocalDateTime now) {
        return new ChatAgentSessionView(
                r.id,
                ChatNumbers.sessionNo(r.id),
                ChatSessionStatus.valueOf(r.status),
                r.language,
                r.page,
                r.listingSlug,
                slugs(r.listSlugs),
                r.agentId,
                r.agentName,
                r.contactId,
                r.contactSubmitted,
                r.opportunityNo,
                r.needsFollowup,
                r.followupReason == null ? null : ChatFollowupReason.valueOf(r.followupReason),
                ChatTime.instant(r.followupAt),
                ChatTime.instant(r.waitDeadlineAt),
                ChatTime.instant(r.unansweredSince),
                r.buyerSeenAt != null && r.buyerSeenAt.isAfter(now.minus(BUYER_ONLINE)),
                r.lastSeq,
                ChatTime.instant(r.lastActivityAt),
                ChatTime.instant(r.createdAt),
                ChatTime.instant(r.closedAt),
                ChatTime.instant(r.reopenUntil),
                r.version);
    }

    /** 给买家：系统消息按会话语言，不带员工 id；只有坐席消息带译文。 */
    List<ChatMessageView> buyerMessages(List<MessageRow> rows, String sessionLanguage) {
        Locale locale = locale(sessionLanguage);
        return rows.stream().map(m -> view(m, locale, false)).toList();
    }

    ChatMessageView buyerMessage(MessageRow m, String sessionLanguage) {
        return view(m, locale(sessionLanguage), false);
    }

    /** 给后台：系统消息用中文。 */
    List<ChatMessageView> staffMessages(List<MessageRow> rows) {
        return rows.stream().map(this::staffMessage).toList();
    }

    ChatMessageView staffMessage(MessageRow m) {
        return view(m, Locale.SIMPLIFIED_CHINESE, true);
    }

    static Locale locale(String language) {
        return "zh".equals(language) ? Locale.SIMPLIFIED_CHINESE : Locale.US;
    }

    static List<String> slugs(String json) {
        return json == null ? List.of() : JSON.readValue(json, new TypeReference<List<String>>() {});
    }

    private ChatMessageView view(MessageRow m, Locale locale, boolean staff) {
        ChatSystemCode code = m.systemCode() == null ? null : ChatSystemCode.valueOf(m.systemCode());
        String text;
        if (code != null) {
            text = messages.text("CHAT_SYSTEM." + code.name(), List.of(), code.name(), locale);
        } else {
            text = m.textCipher() == null ? "" : secrets.decrypt(m.textCipher());
        }
        // 给买家的只有坐席消息带译文：AI 的中文译文是给坐席看的，没有过两层检查
        String translations =
                staff || ChatSender.AGENT.name().equals(m.sender()) ? secrets.decrypt(m.translationsCipher()) : null;
        return new ChatMessageView(
                m.seq(),
                ChatSender.valueOf(m.sender()),
                code,
                text,
                code == null ? m.language() : "zh".equals(locale.getLanguage()) ? "zh" : "en",
                translations == null
                        ? Map.of()
                        : JSON.readValue(translations, new TypeReference<Map<String, String>>() {}),
                secrets.decrypt(m.originalCipher()),
                m.citations() == null
                        ? List.of()
                        : JSON.readValue(m.citations(), new TypeReference<List<Citation>>() {}),
                ChatTime.instant(m.createdAt()),
                m.clientMessageId(),
                staff ? m.agentId() : null,
                m.translationFailed());
    }
}
