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

    private static final JsonMapper JSON = JsonMapper.builder().build();

    private SkillOutputCheck() {}

    /**
     * 交给校验的事实（全部来自读工具与业务接口，不来自 AI）。
     *
     * @param knownRefs 已查到的订单号与包裹号
     * @param ruleHits 系统规则已命中的项（评价审核：有命中就只能转人）
     * @param orderPresent 工单关联了能查到的订单（订单状态类回复必须有）
     */
    public record Facts(Set<String> knownRefs, List<String> ruleHits, boolean orderPresent) {

        public Facts {
            knownRefs = knownRefs == null ? Set.of() : Set.copyOf(knownRefs);
            ruleHits = ruleHits == null ? List.of() : List.copyOf(ruleHits);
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
