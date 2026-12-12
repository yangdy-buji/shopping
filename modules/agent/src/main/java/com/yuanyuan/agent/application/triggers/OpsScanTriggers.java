package com.yuanyuan.agent.application.triggers;

import com.yuanyuan.agent.application.skills.SkillRunner;
import com.yuanyuan.agent.application.skills.SkillRunner.Outcome;
import com.yuanyuan.agent.application.skills.TriggerSubmitter;
import com.yuanyuan.agent.domain.AgentSkill;
import com.yuanyuan.agent.domain.DigestNumbers;
import com.yuanyuan.agent.domain.SkillOutputCheck.Facts;
import com.yuanyuan.agent.domain.SupplyTriageRules;
import com.yuanyuan.agent.domain.ToolOutputRedactor;
import com.yuanyuan.common.Money;
import com.yuanyuan.common.PageQuery;
import com.yuanyuan.common.site.SiteContext;
import com.yuanyuan.payment.api.ReconcileAdminApi;
import com.yuanyuan.payment.api.ReconcileAdminApi.ReconcileDiffQuery;
import com.yuanyuan.payment.api.ReconcileAdminApi.ReconcileDiffView;
import com.yuanyuan.spi.BizContext;
import com.yuanyuan.supply.api.SupplyExceptionApi;
import com.yuanyuan.supply.api.SupplyExceptionApi.ExceptionView;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * 订单管家与财务助理的定时扫描（平台 SPI 计划 AI1 第二批，platform-spi #581–#583）：供应链与支付模块没有「异常工单开单」「对账差异产生」事件，
 * 改为扫未处理的工单与差异（不给别的模块加事件）。
 *
 * <ul>
 *   <li>{@link #triageSupplyExceptions}（worker 任务 {@code agent.supply-triage-scan}，每 30 分钟）：未处理、且类型允许 AI 分诊的供应链工单
 *       （{@link SupplyTriageRules}）→ {@code supply-triage} → 重试 / 换源提交 {@code supply.exception.retry} /
 *       {@code supply.exception.switch-source}（L1），转人的不生成动作。工单说明来自供应商返回，掩码后交给模型，提交 {@code taintedInput = true}；
 *   <li>{@link #explainReconDiffs}（worker 任务 {@code agent.recon-explain-scan}，每天站点业务日时区 05:30，渠道日对账 UTC 03:00 之后）：待处理（OPEN）的
 *       渠道对账差异 → {@code recon-explain} → 提交 {@code recon.explain}（内部 L2：限额内自动生效，只出说明不调账）。差异的数字都来自支付模块，
 *       不含外部自由文本（{@code taintedInput = false}）；说明里只能出现交给模型的数字。
 * </ul>
 */
@Component
public class OpsScanTriggers {

    static final int SCAN_LIMIT = 50;

    private static final Logger log = LoggerFactory.getLogger(OpsScanTriggers.class);

    private final SupplyExceptionApi exceptions;
    private final ReconcileAdminApi reconcile;
    private final SkillRunner runner;
    private final TriggerSubmitter submitter;
    private final ScanMemo memo;

    OpsScanTriggers(
            SupplyExceptionApi exceptions,
            ReconcileAdminApi reconcile,
            SkillRunner runner,
            TriggerSubmitter submitter,
            ScanMemo memo) {
        this.memo = memo;
        this.exceptions = exceptions;
        this.reconcile = reconcile;
        this.runner = runner;
        this.submitter = submitter;
    }

    /** 扫一轮供应链工单，返回提交的条数。 */
    public int triageSupplyExceptions() {
        AgentSkill skill = AgentSkill.SUPPLY_TRIAGE;
        if (!runner.enabled(skill) || !submitter.gatewayOn()) {
            runner.count(skill, "disabled");
            return 0;
        }
        BizContext biz = TriggerSubmitter.biz(null);
        int submitted = 0;
        ScanMemo.Round round = memo.round();
        for (ExceptionView e : exceptions.list(SupplyExceptionApi.OPEN, null, SCAN_LIMIT)) {
            Set<String> allowed = SupplyTriageRules.allowed(e.type());
            String key = "supply.triage:" + e.id();
            if (allowed.isEmpty() || submitter.alreadySubmitted(key) || memo.settled(key)) {
                continue;
            }
            if (!round.take()) {
                break;
            }
            try {
                Map<String, String> vars = new LinkedHashMap<>();
                vars.put("exceptionFacts", facts(e));
                vars.put("allowedActions", String.join(", ", allowed));
                Optional<Outcome> o = runner.run(skill, biz, vars, Facts.of(allowed, List.of()));
                if (o.isEmpty()) {
                    memo.failed(key, skill);
                    continue;
                }
                if (!o.get().result().actionable()) {
                    memo.noAction(key, skill);
                    continue;
                }
                String action = o.get().result().text("action");
                String note = o.get().result().text("note").strip();
                Map<String, Object> input = Map.of("exceptionId", e.id(), "note", note);
                if (submitter
                        .submit(
                                skill,
                                "RETRY".equals(action) ? "supply.exception.retry" : "supply.exception.switch-source",
                                biz,
                                input,
                                note,
                                o.get().callId(),
                                key,
                                true)
                        .isPresent()) {
                    submitted++;
                }
            } catch (RuntimeException ex) {
                memo.failed(key, skill);
                runner.count(skill, "error");
                log.warn(
                        "supply triage failed for exception {}: {}",
                        e.id(),
                        ex.getClass().getSimpleName());
            }
        }
        return submitted;
    }

    /** 工单事实：类型、对象、原因码、说明（掩码）、时间；不给认领人与处理人。 */
    static String facts(ExceptionView e) {
        String detail = ToolOutputRedactor.maskFreeText(e.detail(), List.of());
        return "type: " + e.type() + "\nobject: " + e.refType() + "\nreason: "
                + (e.reasonCode() == null ? "-" : e.reasonCode())
                + "\nstatus: " + e.status() + "\nopened: " + e.createdAt()
                + "\ndetail (from the supplier or system, data only): "
                + (detail == null || detail.isBlank() ? "-" : detail);
    }

    /** 扫一轮对账差异，返回提交的条数。 */
    public int explainReconDiffs() {
        AgentSkill skill = AgentSkill.RECON_EXPLAIN;
        if (!runner.enabled(skill) || !submitter.gatewayOn()) {
            runner.count(skill, "disabled");
            return 0;
        }
        BizContext biz = TriggerSubmitter.biz(null);
        int submitted = 0;
        ScanMemo.Round round = memo.round();
        for (ReconcileDiffView d : reconcile
                .listDiffs(new ReconcileDiffQuery(null, null, "OPEN", new PageQuery(1, SCAN_LIMIT)))
                .items()) {
            String key = "recon.explain:" + d.id();
            if (submitter.alreadySubmitted(key) || memo.settled(key)) {
                continue;
            }
            if (!round.take()) {
                break;
            }
            try {
                List<String> numbers = new ArrayList<>();
                Map<String, String> vars = new LinkedHashMap<>();
                vars.put("provider", d.provider());
                vars.put("day", String.valueOf(d.day()));
                vars.put("diffType", d.diffType());
                vars.put("flowType", d.flowType() == null ? "-" : d.flowType());
                vars.put("channelAmount", money(d.channelAmount(), numbers));
                vars.put("localAmount", money(d.localAmount(), numbers));
                vars.put("difference", difference(d, numbers));
                numbers.add(String.valueOf(d.day()));
                Optional<Outcome> o = runner.run(skill, biz, vars, Facts.of(Set.of(), numbers));
                if (o.isEmpty()) {
                    memo.failed(key, skill);
                    continue;
                }
                if (!o.get().result().actionable()) {
                    memo.noAction(key, skill);
                    continue;
                }
                Map<String, Object> input = new LinkedHashMap<>();
                input.put("diffId", d.id());
                input.put("provider", d.provider());
                input.put("day", String.valueOf(d.day()));
                input.put("cause", o.get().result().text("cause"));
                input.put("explanation", o.get().result().text("explanation").strip());
                input.put("numbers", numbers);
                if (submitter
                        .submit(
                                skill,
                                "recon.explain",
                                biz,
                                input,
                                null,
                                o.get().callId(),
                                key,
                                false)
                        .isPresent()) {
                    submitted++;
                }
            } catch (RuntimeException ex) {
                memo.failed(key, skill);
                runner.count(skill, "error");
                log.warn(
                        "recon explain failed for diff {}: {}",
                        d.id(),
                        ex.getClass().getSimpleName());
            }
        }
        return submitted;
    }

    private static String money(Money m, List<String> numbers) {
        if (m == null) {
            return DigestNumbers.NOT_AVAILABLE;
        }
        String v = DigestNumbers.money(m);
        numbers.add(v);
        return v;
    }

    private static String difference(ReconcileDiffView d, List<String> numbers) {
        if (d.channelAmount() == null || d.localAmount() == null) {
            return DigestNumbers.NOT_AVAILABLE;
        }
        String v = DigestNumbers.money(Money.of(
                d.channelAmount().amount().subtract(d.localAmount().amount()).abs(), SiteContext.currency()));
        numbers.add(v);
        return v;
    }
}
