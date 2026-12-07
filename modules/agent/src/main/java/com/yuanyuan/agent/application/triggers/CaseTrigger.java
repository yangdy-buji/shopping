package com.yuanyuan.agent.application.triggers;

import com.yuanyuan.agent.api.ReadToolRegistry;
import com.yuanyuan.agent.api.ReadToolRegistry.ToolOutput;
import com.yuanyuan.agent.application.skills.SkillRunner;
import com.yuanyuan.agent.application.skills.SkillRunner.Outcome;
import com.yuanyuan.agent.application.skills.TriggerSubmitter;
import com.yuanyuan.agent.domain.AgentSkill;
import com.yuanyuan.agent.domain.PromptFacts;
import com.yuanyuan.agent.domain.SkillOutputCheck.Facts;
import com.yuanyuan.common.BizException;
import com.yuanyuan.common.event.ListenerExecutors;
import com.yuanyuan.events.cs.CaseCreated;
import com.yuanyuan.spi.BizContext;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.modulith.events.ApplicationModuleListener;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * 新工单触发客服技能（平台 SPI 计划 AI1 步骤 4；AI 自动化页「角色 → 客服：新工单」）：订阅 {@link CaseCreated}（买家或游客的咨询与投诉），
 * 读工具（{@code cases.get}、关联订单的 {@code orders.get}，角色 cs，出口已脱敏）取上下文 → {@code cs-classify} → 提交 {@code cs.classify}；
 * 咨询类、买家没要求人工时再按意图起草回复（订单状态 / 怎么退货且关联了订单 → {@code cs-reply-order-status}，否则 {@code cs-reply-general}）并提交
 * 对应的回复动作（L1，进「待我处理」）。分类开关关闭时不起草回复（回复要按分类的意图选技能）。
 *
 * <p>监听器不开事务（AI 调用在事务外）；任何异常只记日志与指标（不让事件重投，否则会重复调用 AI）。工单文本是外部文本，提交一律
 * {@code taintedInput = true}。动作网关关闭时直接跳过，不调 AI。
 */
@Component
public class CaseTrigger {

    private static final Logger log = LoggerFactory.getLogger(CaseTrigger.class);
    static final Set<String> TYPES = Set.of("INQUIRY", "COMPLAINT");
    static final Set<String> REQUESTERS = Set.of("BUYER", "GUEST");

    private final ReadToolRegistry tools;
    private final SkillRunner runner;
    private final TriggerSubmitter submitter;
    private final JsonMapper json = JsonMapper.builder().build();

    CaseTrigger(ReadToolRegistry tools, SkillRunner runner, TriggerSubmitter submitter) {
        this.tools = tools;
        this.runner = runner;
        this.submitter = submitter;
    }

    @Async(ListenerExecutors.SLOW)
    @ApplicationModuleListener(propagation = Propagation.NOT_SUPPORTED)
    void on(CaseCreated e) {
        if (!TYPES.contains(e.type()) || !REQUESTERS.contains(e.requesterType())) {
            return;
        }
        try {
            handle(e.caseNo(), e.type(), TriggerSubmitter.biz(e.bizCode()));
        } catch (RuntimeException ex) {
            runner.count(AgentSkill.CS_CLASSIFY, "error");
            log.warn("case trigger failed for {}: {}", e.caseNo(), ex.getClass().getSimpleName());
        }
    }

    /** 跑一遍分类与回复（测试入口也用它）。 */
    public void handle(String caseNo, String type, BizContext biz) {
        if (!runner.enabled(AgentSkill.CS_CLASSIFY) || !submitter.gatewayOn()) {
            runner.count(AgentSkill.CS_CLASSIFY, "disabled");
            return;
        }
        String classifyKey = "cs.classify:" + caseNo;
        if (submitter.alreadySubmitted(classifyKey)) {
            runner.count(AgentSkill.CS_CLASSIFY, "duplicate");
            return;
        }
        ToolOutput caseOut = tools.run("cs", "cases.get", json.writeValueAsString(Map.of("caseNo", caseNo)), biz);
        String orderNo =
                json.readTree(caseOut.json()).path("summary").path("orderNo").asString("");
        Optional<ToolOutput> orderOut = orderNo.isBlank() ? Optional.empty() : order(orderNo, biz);
        Set<String> known = orderOut.map(o -> refs(o.json())).orElse(Set.of());
        boolean tainted = caseOut.tainted() || orderOut.map(ToolOutput::tainted).orElse(false);
        Map<String, String> vars = new LinkedHashMap<>();
        vars.put("caseFacts", PromptFacts.compact(caseOut.json()));
        vars.put("orderFacts", orderOut.map(o -> PromptFacts.compact(o.json())).orElse("none"));
        Facts facts = new Facts(known, List.of(), orderOut.isPresent());

        Optional<Outcome> classified = runner.run(AgentSkill.CS_CLASSIFY, biz, vars, facts);
        if (classified.isEmpty()) {
            return;
        }
        var c = classified.get().result();
        Map<String, Object> input = new LinkedHashMap<>();
        input.put("caseNo", caseNo);
        input.put("category", c.text("category"));
        input.put("intent", c.text("intent"));
        input.put("wantsHuman", c.output().get("wantsHuman").asBoolean());
        input.put("summary", c.text("summary"));
        input.put("orderNo", c.text("orderNo"));
        submitter.submit(
                AgentSkill.CS_CLASSIFY,
                "cs.classify",
                biz,
                input,
                c.text("summary"),
                classified.get().callId(),
                classifyKey,
                tainted);

        if (!"INQUIRY".equals(type) || c.output().get("wantsHuman").asBoolean()) {
            return;
        }
        String intent = c.text("intent");
        boolean orderStatus = orderOut.isPresent() && ("ORDER_STATUS".equals(intent) || "HOW_TO_RETURN".equals(intent));
        AgentSkill skill = orderStatus ? AgentSkill.CS_REPLY_ORDER_STATUS : AgentSkill.CS_REPLY_GENERAL;
        String actionCode = orderStatus ? "cs.reply.order-status" : "cs.reply.general";
        String replyKey = "cs.reply:" + caseNo + ":first";
        if (!runner.enabled(skill) || submitter.alreadySubmitted(replyKey)) {
            return;
        }
        Optional<Outcome> drafted = runner.run(skill, biz, vars, facts);
        if (drafted.isEmpty() || !drafted.get().result().actionable()) {
            return;
        }
        var d = drafted.get().result();
        Map<String, Object> reply = new LinkedHashMap<>();
        reply.put("caseNo", caseNo);
        reply.put("content", d.text("reply").strip());
        List<String> cited = new java.util.ArrayList<>();
        d.output().get("citedOrderNos").forEach(n -> cited.add(n.asString().strip()));
        reply.put("citedOrderNos", cited);
        submitter.submit(
                skill, actionCode, biz, reply, c.text("summary"), drafted.get().callId(), replyKey, tainted);
    }

    private Optional<ToolOutput> order(String orderNo, BizContext biz) {
        try {
            return Optional.of(tools.run("cs", "orders.get", json.writeValueAsString(Map.of("orderNo", orderNo)), biz));
        } catch (BizException e) {
            return Optional.empty();
        }
    }

    /** 订单工具输出里的订单号、父单号与包裹号。 */
    Set<String> refs(String orderJson) {
        Set<String> out = new LinkedHashSet<>();
        JsonNode n = json.readTree(orderJson);
        add(out, n.path("orderNo").asString(""));
        add(out, n.path("parentOrderNo").asString(""));
        for (JsonNode p : n.path("packages")) {
            add(out, p.path("packageNo").asString(""));
        }
        return out;
    }

    private static void add(Set<String> out, String v) {
        if (v != null && !v.isBlank()) {
            out.add(v.strip());
        }
    }
}
