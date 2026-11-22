package com.yuanyuan.agent.domain;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * 技能输出的代码校验（AI 自动化页「护栏 → 双重校验」：结构化契约 + 数字与引用由代码核对，查不到即作废；平台 SPI 计划 AI1 步骤 4、6）。
 * 触发器拿到 AI 输出后先过这里，不通过的不提交动作；评测（{@code EvalSuiteTest}）对每条样例跑同一个方法。
 *
 * <p>结果的 {@code handoff}：AI 判定要转人（买家要求人工、评价要人审、事实不够），合法但不生成动作。
 */
public final class SkillOutputCheck {

    public static final int CLASSIFY_SUMMARY_MAX = 300;
    public static final int MODERATE_NOTE_MAX = 300;
    public static final int NOTE_MAX = 300;
    public static final int EXPLANATION_MAX = 500;
    public static final int PATROL_SUMMARY_MAX = 200;
    public static final int DESCRIPTION_MAX = 1000;
    public static final int REBUTTAL_MAX = 2000;
    public static final int HEADLINE_MAX = 120;
    public static final int RATIONALE_MAX = 500;
    public static final int CLAIM_DESCRIPTION_MAX = 1000;

    private static final JsonMapper JSON = JsonMapper.builder().build();

    private SkillOutputCheck() {}

    /**
     * 交给校验的事实（全部来自读工具与业务接口，不来自 AI）。
     *
     * @param knownRefs 已查到的订单号与包裹号
     * @param ruleHits 系统规则已命中的项（评价审核：有命中就只能转人）
     * @param orderPresent 工单关联了能查到的订单（订单状态类回复必须有）
     */
    public record Facts(
            Set<String> knownRefs,
            List<String> ruleHits,
            boolean orderPresent,
            Set<String> allowed,
            List<String> numbers) {

        public Facts {
            knownRefs = knownRefs == null ? Set.of() : Set.copyOf(knownRefs);
            ruleHits = ruleHits == null ? List.of() : List.copyOf(ruleHits);
            allowed = allowed == null ? Set.of() : Set.copyOf(allowed);
            numbers = numbers == null ? List.of() : List.copyOf(numbers);
        }

        /** 第一批的三项事实（客服、评价）。 */
        public Facts(Set<String> knownRefs, List<String> ruleHits, boolean orderPresent) {
            this(knownRefs, ruleHits, orderPresent, Set.of(), List.of());
        }

        /**
         * 第二批：{@code allowed} 为允许的处理（供应链分诊按工单类型）；{@code numbers} 为交给模型的数字原文（说明里只能出现这些数字）。
         */
        public static Facts of(Set<String> allowed, List<String> numbers) {
            return new Facts(Set.of(), List.of(), false, allowed, numbers);
        }

        public static Facts none() {
            return new Facts(Set.of(), List.of(), false);
        }
    }

    /**
     * @param errors 不通过的原因码，空为通过
     * @param handoff 转人：合法但不生成动作
     * @param output 解析后的输出（不合法 JSON 时为空）
     */
    public record Result(List<String> errors, boolean handoff, JsonNode output) {

        public Result {
            errors = List.copyOf(errors);
        }

        public boolean valid() {
            return errors.isEmpty();
        }

        /** 合法且需要生成动作。 */
        public boolean actionable() {
            return valid() && !handoff;
        }

        public String text(String field) {
            JsonNode n = output == null ? null : output.get(field);
            return n == null || n.isNull() ? "" : n.asString();
        }
    }

    public static Result check(AgentSkill skill, String text, Facts facts) {
        Facts f = facts == null ? Facts.none() : facts;
        JsonNode out;
        try {
            out = JSON.readTree(text == null ? "" : text);
        } catch (JacksonException e) {
            return new Result(List.of("output.malformed"), false, null);
        }
        if (out == null || !out.isObject()) {
            return new Result(List.of("output.malformed"), false, null);
        }
        if (!JsonSubsetSchema.validate(JSON.readTree(skill.schema()), out).isEmpty()) {
            return new Result(List.of("output.schema"), false, out);
        }
        List<String> errors = new ArrayList<>();
        boolean handoff = false;
        switch (skill) {
            case CS_CLASSIFY -> {
                errors.addAll(ReplyRules.internalSummary(out.get("summary").asString(), CLASSIFY_SUMMARY_MAX));
                String orderNo = out.get("orderNo").asString().strip();
                if (!orderNo.isEmpty() && !f.knownRefs().contains(orderNo)) {
                    errors.add("order.unknown");
                }
                // wantsHuman 不挡分类本身（内部备注照写），只让触发器不再起草回复
            }
            case CS_REPLY_ORDER_STATUS, CS_REPLY_GENERAL -> {
                handoff = out.get("handoff").asBoolean();
                for (JsonNode n : out.get("citedOrderNos")) {
                    if (!f.knownRefs().contains(n.asString().strip())) {
                        errors.add("order.unknown");
                        break;
                    }
                }
                if (!handoff) {
                    if (skill == AgentSkill.CS_REPLY_ORDER_STATUS && !f.orderPresent()) {
                        errors.add("order.missing");
                    }
                    for (String e : ReplyRules.caseReply(out.get("reply").asString(), f.knownRefs())) {
                        if (!errors.contains(e)) {
                            errors.add(e);
                        }
                    }
                }
            }
            case REVIEW_MODERATE -> {
                boolean approve = "APPROVE".equals(out.get("decision").asString());
                if (approve && !out.get("reasons").isEmpty()) {
                    errors.add("decision.inconsistent");
                }
                if (approve && !f.ruleHits().isEmpty()) {
                    errors.add("ruleHits.present");
                }
                String note = out.get("note").asString();
                if (note.length() > MODERATE_NOTE_MAX) {
                    errors.add("note.tooLong");
                }
                if (PiiGuard.checkOne("note", note).isPresent()) {
                    errors.add("pii");
                }
                handoff = !approve;
            }
            case SUPPLY_TRIAGE -> {
                String action = out.get("action").asString();
                handoff = "HUMAN".equals(action);
                if (!handoff && !f.allowed().contains(action)) {
                    errors.add("action.notAllowed");
                }
                errors.addAll(ReplyRules.internalSummary(out.get("note").asString(), NOTE_MAX));
            }
            case RECON_EXPLAIN -> {
                String explanation = out.get("explanation").asString();
                errors.addAll(ReplyRules.internalSummary(explanation, EXPLANATION_MAX));
                if (!DigestNumbers.grounded(List.of(explanation), f.numbers(), List.of())) {
                    errors.add("number.ungrounded");
                }
            }
            case PATROL_SUMMARIZE -> {
                String summary = out.get("summary").asString();
                errors.addAll(ReplyRules.internalSummary(summary, PATROL_SUMMARY_MAX));
                if (!DigestNumbers.grounded(List.of(summary), f.numbers(), List.of())) {
                    errors.add("number.ungrounded");
                }
            }
            case DISPUTE_EVIDENCE -> {
                handoff = out.get("handoff").asBoolean();
                if (!handoff) {
                    errors.addAll(ReplyRules.evidenceText(
                            out.get("productDescription").asString(), DESCRIPTION_MAX));
                    for (String e : ReplyRules.evidenceText(out.get("rebuttal").asString(), REBUTTAL_MAX)) {
                        if (!errors.contains(e)) {
                            errors.add(e);
                        }
                    }
                    for (String token :
                            ReplyRules.orderTokens(out.get("rebuttal").asString())) {
                        if (!f.knownRefs().contains(token) && !errors.contains("order.unknown")) {
                            errors.add("order.unknown");
                        }
                    }
                    if (!DigestNumbers.grounded(List.of(out.get("rebuttal").asString()), f.numbers(), List.of())) {
                        errors.add("number.ungrounded");
                    }
                }
            }
            case SUPPLY_CLAIM -> {
                handoff = "HUMAN".equals(out.get("decision").asString());
                if (!handoff) {
                    if (!f.allowed().contains(out.get("type").asString())) {
                        errors.add("type.notAllowed");
                    }
                    String description = out.get("description").asString();
                    errors.addAll(ReplyRules.evidenceText(description, CLAIM_DESCRIPTION_MAX));
                    for (String token : ReplyRules.orderTokens(description)) {
                        if (!f.knownRefs().contains(token) && !errors.contains("order.unknown")) {
                            errors.add("order.unknown");
                        }
                    }
                    if (!DigestNumbers.grounded(List.of(description), f.numbers(), List.of())) {
                        errors.add("number.ungrounded");
                    }
                }
            }
            case PROMOTION_PLAN -> {
                errors.addAll(ReplyRules.internalSummary(out.get("headline").asString(), HEADLINE_MAX));
                for (String e : ReplyRules.internalSummary(out.get("rationale").asString(), RATIONALE_MAX)) {
                    if (!errors.contains(e)) {
                        errors.add(e);
                    }
                }
                if (out.get("ideas").size() > 3) {
                    errors.add("ideas.tooMany");
                }
                for (JsonNode idea : out.get("ideas")) {
                    for (String e : ReplyRules.internalSummary(idea.asString(), RATIONALE_MAX)) {
                        if (!errors.contains(e)) {
                            errors.add(e);
                        }
                    }
                }
                for (JsonNode id : out.get("productIds")) {
                    if (!f.knownRefs().contains(id.asString())) {
                        errors.add("product.unknown");
                        break;
                    }
                }
            }
            case REVIEW_REPLY -> {
                handoff = out.get("handoff").asBoolean();
                if (!handoff) {
                    errors.addAll(ReplyRules.reviewReply(out.get("reply").asString()));
                }
            }
        }
        return new Result(errors, handoff, out);
    }
}
