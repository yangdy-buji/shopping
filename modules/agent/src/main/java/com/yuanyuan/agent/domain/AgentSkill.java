package com.yuanyuan.agent.domain;

import java.util.Arrays;
import java.util.List;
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
            "required":["reply","handoff"],"additionalProperties":false}"""),

    /** 供应链异常工单分诊：重试 / 换源 / 转人（supply.exception.retry、supply.exception.switch-source；AI1 第二批）。 */
    SUPPLY_TRIAGE(
            "supply-triage",
            "supply.exception.retry",
            List.of("supply.exception.switch-source"),
            "order-steward",
            "LIGHT",
            """
            {"type":"object","properties":{
            "action":{"type":"string","enum":["RETRY","SWITCH_SOURCE","HUMAN"]},
            "note":{"type":"string"}},
            "required":["action","note"],"additionalProperties":false}"""),

    /** 对账差异的原因说明：只出说明不调账（recon.explain，内部 L2；AI1 第二批）。 */
    RECON_EXPLAIN("recon-explain", "recon.explain", "finance", "LIGHT", """
            {"type":"object","properties":{
            "cause":{"type":"string","enum":["TIMING","FEE","ROUNDING","MISSING_LOCAL","MISSING_CHANNEL","DUPLICATE","UNKNOWN"]},
            "explanation":{"type":"string"}},
            "required":["cause","explanation"],"additionalProperties":false}"""),

    /** 巡检发现的一句话摘要（patrol.finding 的依据；AI1 第二批）。 */
    PATROL_SUMMARIZE("patrol-summarize", "patrol.finding", "ops", "LIGHT", """
            {"type":"object","properties":{
            "summary":{"type":"string"}},
            "required":["summary"],"additionalProperties":false}"""),

    /** 拒付证据草稿：商品描述与抗辩说明（dispute.evidence.prepare，只存草稿、提交永远人工；AI1 第三批）。 */
    DISPUTE_EVIDENCE("dispute-evidence", "dispute.evidence.prepare", "cs", "STANDARD", """
            {"type":"object","properties":{
            "productDescription":{"type":"string"},
            "rebuttal":{"type":"string"},
            "handoff":{"type":"boolean"}},
            "required":["productDescription","rebuttal","handoff"],"additionalProperties":false}"""),

    /**
     * 向供应商提交索赔：确认类型并写给供应商的说明，金额由代码取可赔上限（supply.claim.submit，L1；S9 之后接入，platform-spi #914）。
     */
    SUPPLY_CLAIM("supply-claim", "supply.claim.submit", "order-steward", "LIGHT", """
            {"type":"object","properties":{
            "decision":{"type":"string","enum":["SUBMIT","HUMAN"]},
            "type":{"type":"string","enum":["REFUND","RESHIP"]},
            "description":{"type":"string"}},
            "required":["decision","type","description"],"additionalProperties":false}"""),

    /** 促销与优惠券方案（promotion.plan，L0 只出方案，预算由人定；AI1 第三批）。 */
    PROMOTION_PLAN("promotion-plan", "promotion.plan", "marketer", "STANDARD", """
            {"type":"object","properties":{
            "headline":{"type":"string"},
            "rationale":{"type":"string"},
            "ideas":{"type":"array","items":{"type":"string"}},
            "productIds":{"type":"array","items":{"type":"integer"}}},
            "required":["headline","rationale","ideas","productIds"],"additionalProperties":false}""");

    private final String code;
    private final String actionCode;
    private final String role;
    private final String tier;
    private final String schema;
    private final List<String> alsoProduces;

    AgentSkill(String code, String actionCode, String role, String tier, String schema) {
        this(code, actionCode, List.of(), role, tier, schema);
    }

    AgentSkill(String code, String actionCode, List<String> alsoProduces, String role, String tier, String schema) {
        this.code = code;
        this.actionCode = actionCode;
        this.alsoProduces = List.copyOf(alsoProduces);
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
                .filter(s -> s.actionCodes().contains(actionCode))
                .findFirst();
    }

    /**
     * 技能产出的全部动作编码：主动作在前，另加同一输出契约下的其它动作（如供应链分诊的重试与换源，platform-spi #918）。
     */
    public List<String> actionCodes() {
        List<String> out = new java.util.ArrayList<>();
        out.add(actionCode);
        out.addAll(alsoProduces);
        return List.copyOf(out);
    }

    /**
     * 产出的动作是否风险四问全低的内部动作（读过外部文本也按策略级别处理，platform-spi #564）；须与动作的 {@code risk()} 一致
     * （app {@code AgentActionsIntegrationTest#everyActionHasCodeLimitsRollbackAndSkill} 核对）。
     */
    public boolean internalLowRisk() {
        return this == CS_CLASSIFY || this == RECON_EXPLAIN || this == PATROL_SUMMARIZE || this == PROMOTION_PLAN;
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
