package com.yuanyuan.agent.application.triggers;

import com.yuanyuan.agent.application.skills.SkillRunner;
import com.yuanyuan.agent.application.skills.SkillRunner.Outcome;
import com.yuanyuan.agent.application.skills.TriggerSubmitter;
import com.yuanyuan.agent.domain.AgentSkill;
import com.yuanyuan.agent.domain.DigestNumbers;
import com.yuanyuan.agent.domain.PromptFacts;
import com.yuanyuan.agent.domain.SkillOutputCheck.Facts;
import com.yuanyuan.analytics.api.ProductTrafficApi;
import com.yuanyuan.analytics.api.ProductTrafficApi.ProductOrders;
import com.yuanyuan.common.BizException;
import com.yuanyuan.common.PageQuery;
import com.yuanyuan.common.event.ListenerExecutors;
import com.yuanyuan.common.site.SiteContext;
import com.yuanyuan.events.fulfillment.LineQuantity;
import com.yuanyuan.events.fulfillment.PackageLost;
import com.yuanyuan.events.payment.DisputeOpened;
import com.yuanyuan.spi.BizContext;
import com.yuanyuan.trade.api.OpsOrderApi;
import com.yuanyuan.trade.api.OpsOrderApi.OpsOrderQuery;
import com.yuanyuan.trade.api.OrderDetailView;
import com.yuanyuan.trade.api.SellerOrderRowView;
import java.time.Clock;
import java.time.DayOfWeek;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.temporal.TemporalAdjusters;
import java.util.ArrayList;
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
import tools.jackson.databind.json.JsonMapper;

/**
 * 第三批的触发（平台 SPI 计划 AI1 第三批，platform-spi #590–#595）。
 *
 * <ul>
 *   <li><b>丢件补救</b>：订阅 {@link PackageLost} → 提交 {@code aftersale.logistics-remedy}（来源 ROLE:order-steward，仅退款 REFUND_ONLY_SHIPPED，
 *       人在收件箱可「修改后批准」改成补发 RESHIP），按代码算金额，<b>不调 AI</b>（开关 {@code agent.trigger.logistics-remedy}）。幂等键
 *       {@code aftersale.logistics-remedy:<包裹号>}；超出单笔上限、买家本月已补救过等由动作校验拒绝（REJECTED，不进收件箱，人在售后页照常处理）；
 *   <li><b>拒付证据</b>：订阅 {@link DisputeOpened} → 取父单下各子单的订单事实（读工具出口同样的脱敏字段）→ {@code dispute-evidence} 写商品描述与抗辩说明，
 *       代码填承运商、运单号与发货日期 → 提交 {@code dispute.evidence.prepare}（L1，只存草稿，提交永远人工）；
 *   <li><b>促销方案</b>：{@link #planPromotion}（worker 任务 {@code agent.promotion-plan}，每周一站点业务日时区 07:30）→ 近 14 天按商品订单数前 20 →
 *       {@code promotion-plan} → 提交 {@code promotion.plan}（L0 只建议，幂等键 {@code promotion.plan:<业务周一>}）。
 * </ul>
 */
@Component
public class MoneyTriggers {

    static final String REMEDY = "logistics-remedy";
    static final ZoneId ZONE = SiteContext.businessZone();

    private static final Logger log = LoggerFactory.getLogger(MoneyTriggers.class);

    private final SkillRunner runner;
    private final TriggerSubmitter submitter;
    private final OpsOrderApi orders;
    private final ProductTrafficApi traffic;
    private final Clock clock;
    private final JsonMapper json = JsonMapper.builder().build();

    MoneyTriggers(
            SkillRunner runner,
            TriggerSubmitter submitter,
            OpsOrderApi orders,
            ProductTrafficApi traffic,
            Clock clock) {
        this.runner = runner;
        this.submitter = submitter;
        this.orders = orders;
        this.traffic = traffic;
        this.clock = clock;
    }

    // ---------------------------------------------------------------- 丢件补救

    @Async(ListenerExecutors.SLOW)
    @ApplicationModuleListener(propagation = Propagation.NOT_SUPPORTED)
    void on(PackageLost e) {
        try {
            remedy(e);
        } catch (RuntimeException ex) {
            runner.count(REMEDY, "error");
            log.warn(
                    "logistics remedy trigger failed for package {}: {}",
                    e.packageNo(),
                    ex.getClass().getSimpleName());
        }
    }

    /** 提交一条补救（测试入口也用它）；返回是否进了收件箱。 */
    public boolean remedy(PackageLost e) {
        if (!runner.enabled(REMEDY)
                || !submitter.gatewayOn()
                || e.lines() == null
                || e.lines().isEmpty()) {
            runner.count(REMEDY, "disabled");
            return false;
        }
        List<Map<String, Object>> items = new ArrayList<>();
        for (LineQuantity l : e.lines()) {
            items.add(Map.of("itemId", l.itemId(), "quantity", l.quantity().value()));
        }
        Map<String, Object> input = new LinkedHashMap<>();
        input.put("orderNo", e.orderNo());
        input.put("buyerId", e.buyerId());
        input.put("packageNo", e.packageNo());
        input.put("type", "REFUND_ONLY_SHIPPED");
        input.put("items", items);
        return submitter
                .submitRule(
                        REMEDY,
                        "order-steward",
                        "aftersale.logistics-remedy",
                        TriggerSubmitter.biz(e.bizCode()),
                        input,
                        "aftersale.logistics-remedy:" + e.packageNo())
                .map(r -> r.inboxItemId() != null)
                .orElse(false);
    }

    // ---------------------------------------------------------------- 拒付证据

    @Async(ListenerExecutors.SLOW)
    @ApplicationModuleListener(propagation = Propagation.NOT_SUPPORTED)
    void on(DisputeOpened e) {
        try {
            evidence(e.disputeNo(), e.parentOrderNo(), e.reason(), TriggerSubmitter.biz(e.bizCode()));
        } catch (RuntimeException ex) {
            runner.count(AgentSkill.DISPUTE_EVIDENCE, "error");
            log.warn(
                    "dispute evidence trigger failed for {}: {}",
                    e.disputeNo(),
                    ex.getClass().getSimpleName());
        }
    }

    /** 起草证据（测试入口也用它）；返回是否提交。 */
    public boolean evidence(String disputeNo, String parentOrderNo, String reason, BizContext biz) {
        AgentSkill skill = AgentSkill.DISPUTE_EVIDENCE;
        String key = "dispute.evidence.prepare:" + disputeNo;
        if (!runner.enabled(skill) || !submitter.gatewayOn() || submitter.alreadySubmitted(key)) {
            runner.count(skill, "disabled");
            return false;
        }
        List<OrderDetailView> details = orderDetails(parentOrderNo);
        if (details.isEmpty()) {
            return false;
        }
        OrderEvidence ev = collect(details);
        Map<String, String> vars = new LinkedHashMap<>();
        vars.put("reason", reason == null ? "unknown" : reason);
        vars.put("orderFacts", ev.facts().toString().strip());
        Optional<Outcome> o =
                runner.run(skill, biz, vars, new Facts(ev.refs(), List.of(), true, Set.of(), ev.numbers()));
        if (o.isEmpty() || !o.get().result().actionable()) {
            return false;
        }
        Map<String, String> fields = evidenceFields(o.get(), ev);
        Map<String, Object> input = new LinkedHashMap<>();
        input.put("disputeNo", disputeNo);
        input.put("fields", fields);
        return submitter
                .submit(
                        skill,
                        "dispute.evidence.prepare",
                        biz,
                        input,
                        null,
                        o.get().callId(),
                        key,
                        false)
                .isPresent();
    }

    /** 查父单下的子单详情（最多 20 个，查不到的跳过）。 */
    private List<OrderDetailView> orderDetails(String parentOrderNo) {
        List<OrderDetailView> details = new ArrayList<>();
        for (SellerOrderRowView row : orders.search(
                        new OpsOrderQuery(null, parentOrderNo, null, null, null, null, null, new PageQuery(1, 20)))
                .items()) {
            try {
                details.add(orders.detail(row.orderNo()));
            } catch (BizException ignored) {
                // 查不到的子单跳过
            }
        }
        return details;
    }

    /** 从子单详情收集的证据素材：可引用编号、数字核对用的订单事实、给模型的事实文本、第一个有运单号的包裹与首个发货日。 */
    private record OrderEvidence(
            Set<String> refs,
            List<String> numbers,
            StringBuilder facts,
            String carrier,
            String tracking,
            String shipped) {}

    /** 汇总各子单的编号、订单事实、承运商与运单号、发货日。 */
    private OrderEvidence collect(List<OrderDetailView> details) {
        Set<String> refs = new LinkedHashSet<>();
        List<String> numbers = new ArrayList<>();
        StringBuilder facts = new StringBuilder();
        String carrier = null;
        String tracking = null;
        String shipped = null;
        for (OrderDetailView d : details) {
            refs.add(d.orderNo());
            refs.add(d.parentOrderNo());
            facts.append(PromptFacts.compact(json.writeValueAsString(orderFacts(d))))
                    .append('\n');
            numbers.add(json.writeValueAsString(orderFacts(d)));
            if (d.packages() != null) {
                for (OrderDetailView.PackageBrief p : d.packages()) {
                    refs.add(p.packageNo());
                    if (tracking == null && p.trackingNo() != null) {
                        carrier = p.carrier();
                        tracking = p.trackingNo();
                    }
                }
            }
            if (shipped == null && d.timeline() != null) {
                shipped = d.timeline().stream()
                        .filter(t ->
                                t.label() != null && t.label().toLowerCase().contains("ship") && t.at() != null)
                        .map(t -> LocalDate.ofInstant(t.at(), ZONE).toString())
                        .findFirst()
                        .orElse(null);
            }
        }
        return new OrderEvidence(refs, numbers, facts, carrier, tracking, shipped);
    }

    /** 证据字段：模型给的商品描述与反驳正文，有则加承运商、运单号与发货日。 */
    private static Map<String, String> evidenceFields(Outcome o, OrderEvidence ev) {
        Map<String, String> fields = new LinkedHashMap<>();
        fields.put("product_description", o.result().text("productDescription").strip());
        fields.put("uncategorized_text", o.result().text("rebuttal").strip());
        if (ev.carrier() != null) {
            fields.put("shipping_carrier", ev.carrier());
        }
        if (ev.tracking() != null) {
            fields.put("shipping_tracking_number", ev.tracking());
        }
        if (ev.shipped() != null) {
            fields.put("shipping_date", ev.shipped());
        }
        return fields;
    }

    /** 交给模型的订单事实：只放状态、商品行标题与件数、金额、承运商与最近轨迹、时间线（不放收件人与联系方式）。 */
    static Map<String, Object> orderFacts(OrderDetailView d) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("orderNo", d.orderNo());
        m.put("status", d.status() == null ? null : d.status().name());
        m.put("paidAt", d.paidAt() == null ? null : d.paidAt().toString());
        m.put("shipToState", d.receiver() == null ? null : d.receiver().state());
        List<Map<String, Object>> lines = new ArrayList<>();
        if (d.lines() != null) {
            d.lines()
                    .forEach(l -> lines.add(Map.of(
                            "title", l.title() == null ? "" : l.title(),
                            "quantity",
                                    l.quantity().value().stripTrailingZeros().toPlainString(),
                            "paid", DigestNumbers.money(l.payAmount()))));
        }
        m.put("lines", lines);
        List<Map<String, Object>> parcels = new ArrayList<>();
        if (d.packages() != null) {
            d.packages().forEach(p -> {
                Map<String, Object> x = new LinkedHashMap<>();
                x.put("packageNo", p.packageNo());
                x.put("carrier", p.carrier());
                x.put("latestEvent", p.latestEvent());
                parcels.add(x);
            });
        }
        m.put("packages", parcels);
        List<String> timeline = new ArrayList<>();
        if (d.timeline() != null) {
            d.timeline().forEach(t -> timeline.add(t.label() + " " + t.at()));
        }
        m.put("timeline", timeline);
        return m;
    }

    // ---------------------------------------------------------------- 促销方案

    /** 出一份本周的促销方案（返回是否提交）。 */
    public boolean planPromotion() {
        AgentSkill skill = AgentSkill.PROMOTION_PLAN;
        LocalDate monday = LocalDate.now(clock.withZone(ZONE)).with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY));
        String key = "promotion.plan:" + monday;
        if (!runner.enabled(skill) || !submitter.gatewayOn() || submitter.alreadySubmitted(key)) {
            runner.count(skill, "disabled");
            return false;
        }
        Instant now = clock.instant();
        List<ProductOrders> top = traffic.ordersByProduct(now.minus(Duration.ofDays(14)), now, 20);
        if (top.isEmpty()) {
            return false;
        }
        Set<String> refs = new LinkedHashSet<>();
        StringBuilder facts = new StringBuilder();
        for (ProductOrders p : top) {
            refs.add(String.valueOf(p.productId()));
            facts.append("productId ")
                    .append(p.productId())
                    .append(": ")
                    .append(p.title())
                    .append(", orders in 14 days ")
                    .append(p.orders())
                    .append('\n');
        }
        Map<String, String> vars = new LinkedHashMap<>();
        vars.put("weekOf", monday.toString());
        vars.put("products", facts.toString().strip());
        Optional<Outcome> o = runner.run(skill, TriggerSubmitter.biz(null), vars, new Facts(refs, List.of(), false));
        if (o.isEmpty() || !o.get().result().actionable()) {
            return false;
        }
        List<String> ideas = new ArrayList<>();
        o.get()
                .result()
                .output()
                .get("ideas")
                .forEach(n -> ideas.add(n.asString().strip()));
        List<Long> ids = new ArrayList<>();
        o.get().result().output().get("productIds").forEach(n -> ids.add(n.asLong()));
        Map<String, Object> input = new LinkedHashMap<>();
        input.put("weekOf", monday.toString());
        input.put("headline", o.get().result().text("headline").strip());
        input.put("rationale", o.get().result().text("rationale").strip());
        input.put("ideas", ideas);
        input.put("productIds", ids);
        return submitter
                .submit(
                        skill,
                        "promotion.plan",
                        TriggerSubmitter.biz(null),
                        input,
                        null,
                        o.get().callId(),
                        key,
                        false)
                .isPresent();
    }
}
