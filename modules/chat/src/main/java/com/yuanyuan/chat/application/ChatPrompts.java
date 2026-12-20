package com.yuanyuan.chat.application;

import com.yuanyuan.agent.api.AiCallCommand;
import com.yuanyuan.agent.api.AiTurn;
import com.yuanyuan.agent.api.PiiMode;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/** 四个聊天技能的调用形状：技能、角色、档位与公开变量须与 agent 的 ConversationSkill 一致；提示词正文改了要升版本并用迁移登记。 */
final class ChatPrompts {

    private static final int VERSION = 1;

    /** 接待回答的提示词版本：v2 要求中文回答用全角标点（变更 5-#795，迁移 V202612229513 登记）；v1 留着给滚动发布时的旧实例。 */
    static final int REPLY_VERSION = 2;

    private static final String REPLY_SCHEMA = """
            {"type":"object","additionalProperties":false,
             "required":["answer","language","intent","needsHuman","handoffReason","buyerState","collected","citedRefs","citedArticles"],
             "properties":{
               "answer":{"type":"string"},
               "language":{"type":"string"},
               "intent":{"type":"string","enum":["GENERAL","PRODUCT","PRICING","SAMPLE","CUSTOMIZATION","LOGISTICS","CONTRACT","PAYMENT","CLAIM","ACCOUNT","OTHER"]},
               "needsHuman":{"type":"boolean"},
               "handoffReason":{"type":"string","enum":["NONE","REQUESTED","PRICING","CONTRACT","PAYMENT","CLAIM","OTHER"]},
               "buyerState":{"type":"string","enum":["CONTINUE","UNRESOLVED","NEW_TOPIC"]},
               "collected":{"type":"object","additionalProperties":false,
                 "required":["items","quantity","market","timing","customization"],
                 "properties":{"items":{"type":"string"},"quantity":{"type":"string"},"market":{"type":"string"},
                   "timing":{"type":"string"},"customization":{"type":"string"}}},
               "citedRefs":{"type":"array","items":{"type":"string"}},
               "citedArticles":{"type":"array","items":{"type":"string"}}}}
            """;

    /** reason 的长度由代码截断：结构化输出不支持 maxLength。 */
    private static final String REVIEW_SCHEMA = """
            {"type":"object","additionalProperties":false,
             "required":["commitment","unsupportedClaim","sourcing","claimedAction","wrongLanguage","contact","reason"],
             "properties":{"commitment":{"type":"boolean"},"unsupportedClaim":{"type":"boolean"},
               "sourcing":{"type":"boolean"},"claimedAction":{"type":"boolean"},"wrongLanguage":{"type":"boolean"},
               "contact":{"type":"boolean"},
               "reason":{"type":"string"}}}
            """;

    private static final String SUMMARY_SCHEMA = """
            {"type":"object","additionalProperties":false,
             "required":["companyRole","items","quantity","market","useCase","customization","timing","budget","concerns",
                         "unresolved","nextStep","aiAnswered","messageRefs"],
             "properties":{
               "companyRole":{"type":"string"},"items":{"type":"string"},"quantity":{"type":"string"},
               "market":{"type":"string"},"useCase":{"type":"string"},"customization":{"type":"string"},
               "timing":{"type":"string"},"budget":{"type":"string"},
               "concerns":{"type":"array","items":{"type":"string"}},
               "unresolved":{"type":"array","items":{"type":"string"}},
               "nextStep":{"type":"string"},
               "aiAnswered":{"type":"array","items":{"type":"string"}},
               "messageRefs":{"type":"array","items":{"type":"integer"}}}}
            """;

    private static final String TRANSLATE_SCHEMA = """
            {"type":"object","additionalProperties":false,"required":["translation","sourceLanguage"],
             "properties":{"translation":{"type":"string"},"sourceLanguage":{"type":"string"}}}
            """;

    private ChatPrompts() {}

    /** @param message 买家这一轮的话（已脱敏、已转义） */
    static AiCallCommand reply(
            String catalog, String kb, String context, String feedback, String message, List<AiTurn> history) {
        return new AiCallCommand(
                ChatAiCalls.BIZ,
                ChatAiCalls.ROLE,
                "b2b-chat-reply",
                "b2b-chat-reply",
                REPLY_VERSION,
                Map.of("catalog", catalog, "kb", kb, "context", context, "feedback", feedback, "message", message),
                Optional.of(REPLY_SCHEMA),
                "STANDARD",
                2048,
                "low",
                history,
                PiiMode.CONVERSATION,
                Set.of("catalog", "kb"));
    }

    /** @param message 买家这一轮的话；@param answer 最终要发的文字（公开邮箱换成固定词、已转义）；message 已脱敏 */
    static AiCallCommand review(String catalog, String kb, String message, String answer) {
        return new AiCallCommand(
                ChatAiCalls.BIZ,
                ChatAiCalls.ROLE,
                "b2b-chat-review",
                "b2b-chat-review",
                VERSION,
                Map.of("catalog", catalog, "kb", kb, "message", message, "answer", answer),
                Optional.of(REVIEW_SCHEMA),
                "LIGHT",
                1024,
                null,
                List.of(),
                PiiMode.CONVERSATION,
                Set.of("catalog", "kb"));
    }

    static AiCallCommand summary(String earlier, String transcript) {
        return new AiCallCommand(
                ChatAiCalls.BIZ,
                ChatAiCalls.ROLE,
                "b2b-chat-summary",
                "b2b-chat-summary",
                VERSION,
                Map.of("earlier", earlier, "transcript", transcript),
                Optional.of(SUMMARY_SCHEMA),
                "STANDARD",
                3072,
                "low",
                List.of(),
                PiiMode.CONVERSATION,
                Set.of());
    }

    static AiCallCommand translate(String source, String targetLanguage) {
        return new AiCallCommand(
                ChatAiCalls.BIZ,
                ChatAiCalls.ROLE,
                "chat-translate",
                "chat-translate",
                VERSION,
                Map.of("source", source, "targetLanguage", targetLanguage),
                Optional.of(TRANSLATE_SCHEMA),
                "LIGHT",
                4096,
                null,
                List.of(),
                PiiMode.CONVERSATION,
                Set.of());
    }

    /** 回答提示词的固定部分（系统与用户两段，占位符没替换）；只用来估大小。 */
    static String replyInstructions() {
        try (InputStream in =
                ChatPrompts.class.getResourceAsStream("/prompts/b2b-chat-reply/v" + REPLY_VERSION + ".md")) {
            if (in == null) {
                throw new IllegalStateException("prompt b2b-chat-reply v" + REPLY_VERSION + " not found");
            }
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** 买家与坐席写的文字跳不出提示词里的标签；全角与形近的尖括号一样处理。 */
    static String escape(String text) {
        return text.replace("&", "&amp;").replaceAll("[<＜﹤〈⟨‹❮]", "&lt;").replaceAll("[>＞﹥〉⟩›❯]", "&gt;");
    }

    static String unescape(String text) {
        return text.replace("&lt;", "<").replace("&gt;", ">").replace("&amp;", "&");
    }
}
