package com.yuanyuan.chat.api;

import java.time.Instant;
import java.util.List;
import java.util.Map;

/**
 * 一条消息（原文）。
 *
 * @param systemCode SYSTEM 消息的代码；其他为 null
 * @param text 正文；SYSTEM 按会话语言渲染；匿名化后为空串
 * @param translations 译文 {en?, zh?}；没有为空。给买家的只有坐席消息才有
 * @param originalText AI 以其他语言回答时的英文原文；没有为 null
 * @param citations AI 引用；没有为空
 * @param agentId 坐席消息的员工 id（只给后台用）；其他为 null
 * @param translationFailed 需要译文而翻译失败，只能显示原文
 */
public record ChatMessageView(
        int seq,
        ChatSender sender,
        ChatSystemCode systemCode,
        String text,
        String language,
        Map<String, String> translations,
        String originalText,
        List<Citation> citations,
        Instant createdAt,
        String clientMessageId,
        Long agentId,
        boolean translationFailed) {

    public ChatMessageView {
        translations = translations == null ? Map.of() : Map.copyOf(translations);
        citations = citations == null ? List.of() : List.copyOf(citations);
    }

    /** 没有翻译失败标注的形状。 */
    public ChatMessageView(
            int seq,
            ChatSender sender,
            ChatSystemCode systemCode,
            String text,
            String language,
            Map<String, String> translations,
            String originalText,
            List<Citation> citations,
            Instant createdAt,
            String clientMessageId,
            Long agentId) {
        this(
                seq,
                sender,
                systemCode,
                text,
                language,
                translations,
                originalText,
                citations,
                createdAt,
                clientMessageId,
                agentId,
                false);
    }

    /** @param title 双语标题 {en, zh} */
    public record Citation(String refNo, String slug, Map<String, String> title) {}

    /** 不输出正文与译文。 */
    @Override
    public String toString() {
        return "ChatMessageView[seq=" + seq + ", sender=" + sender + ", systemCode=" + systemCode + "]";
    }
}
