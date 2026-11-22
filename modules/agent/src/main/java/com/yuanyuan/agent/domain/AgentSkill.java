package com.yuanyuan.agent.domain;

import java.util.Arrays;
import java.util.Optional;

/**
 * AI1 的技能（平台 SPI 计划 AI1 步骤 3–6，设计变更 platform-spi #560 起）：每个技能 = 角色 + 提示词（{@code prompts/<code>/v<version>.md}，
 * {@code agt_prompt} 登记 SHA-256）+ 结构化输出契约 + 输出校验（{@link SkillOutputCheck}）+ 一组评测样例（{@code evals/<code>/*.json}，
 * {@code EvalSuiteTest} 要求每个技能 ≥ 8 条，缺样例即失败）。
 *
 * <p>输出契约只用 {@link JsonSubsetSchema} 支持的关键字。新技能在这里登记，并补提示词、迁移登记与评测样例。
 */
public enum AgentSkill {

    /** 工单分类、摘要与关联订单（内部，cs.classify）。 */
    CS_CLASSIFY("cs-classify", "cs.classify", "cs", "LIGHT", """
            {"type":"object","properties":{
            "category":{"type":"string","enum":["ORDER_STATUS","RETURN_REFUND","PRODUCT_QUESTION","PAYMENT","ACCOUNT","COMPLAINT","OTHER"]},
            "intent":{"type":"string","enum":["ORDER_STATUS","HOW_TO_RETURN","OTHER"]},
            "wantsHuman":{"type":"boolean"},
            "summary":{"type":"string"},
            "orderNo":{"type":"string"}},
            "required":["category","intent","wantsHuman","summary","orderNo"],"additionalProperties":false}"""),

    /** 订单状态类回复（对外，cs.reply.order-status）。 */
    CS_REPLY_ORDER_STATUS("cs-reply-order-status", "cs.reply.order-status", "cs", "STANDARD", Schemas.REPLY),

    /** 其他工单回复（对外，cs.reply.general）。 */
    CS_REPLY_GENERAL("cs-reply-general", "cs.reply.general", "cs", "STANDARD", Schemas.REPLY),

    /** 评价审核：只能建议通过，其余转人（review.moderate）。 */
    REVIEW_MODERATE("review-moderate", "review.moderate", "cs", "LIGHT", """
            {"type":"object","properties":{
            "decision":{"type":"string","enum":["APPROVE","ESCALATE"]},
            "reasons":{"type":"array","items":{"type":"string","enum":["PERSONAL_INFO","PROFANITY","LINK_OR_AD","NOT_ABOUT_PRODUCT","FAKE_OR_PAID","ILLEGAL","SPAM","OTHER"]}},
            "note":{"type":"string"}},
            "required":["decision","reasons","note"],"additionalProperties":false}"""),

    /** 评价回复（对外，review.reply）。 */
    REVIEW_REPLY("review-reply", "review.reply", "cs", "STANDARD", """
            {"type":"object","properties":{
            "reply":{"type":"string"},
            "handoff":{"type":"boolean"}},
            "required":["reply","handoff"],"additionalProperties":false}""");

    private final String code;
    private final String actionCode;
    private final String role;
    private final String tier;
    private final String schema;

    AgentSkill(String code, String actionCode, String role, String tier, String schema) {
        this.code = code;
        this.actionCode = actionCode;
        this.role = role;
        this.tier = tier;
        this.schema = schema.replace("\n", "");
    }

    /** 技能编码 = 提示词编码 = 开关后缀（{@code agent.trigger.<code>}）。 */
    public String code() {
        return code;
    }

    /** 技能产出提交的动作编码（评测守护：AI 提交的动作都要有技能与样例）。 */
    public String actionCode() {
        return actionCode;
    }

    /** 产出该动作的技能。 */
    public static Optional<AgentSkill> forAction(String actionCode) {
        return Arrays.stream(values())
                .filter(s -> s.actionCode.equals(actionCode))
                .findFirst();
    }

    /** AI 角色（预算子项 {@code agent.ai.role-budget.<角色>}、读工具权限）。 */
    public String role() {
        return role;
    }

    /** 模型档位：LIGHT / STANDARD。 */
    public String tier() {
        return tier;
    }

    /** 当前提示词版本。 */
    public int promptVersion() {
        return 1;
    }

    /** 结构化输出契约（JSON Schema 子集）。 */
    public String schema() {
        return schema;
    }

    public static Optional<AgentSkill> byCode(String code) {
        return Arrays.stream(values()).filter(s -> s.code.equals(code)).findFirst();
    }

    private static final class Schemas {
        static final String REPLY = """
                {"type":"object","properties":{
                "reply":{"type":"string"},
                "citedOrderNos":{"type":"array","items":{"type":"string"}},
                "handoff":{"type":"boolean"}},
                "required":["reply","citedOrderNos","handoff"],"additionalProperties":false}""";
    }
}
