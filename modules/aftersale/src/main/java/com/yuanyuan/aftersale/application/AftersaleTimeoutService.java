package com.yuanyuan.aftersale.application;

import com.yuanyuan.aftersale.api.AftersaleAction;
import com.yuanyuan.aftersale.api.AftersaleStatus;
import com.yuanyuan.aftersale.api.InspectResult;
import com.yuanyuan.aftersale.api.ReturnMethod;
import com.yuanyuan.aftersale.application.AftersaleStore.Actor;
import com.yuanyuan.aftersale.application.AftersaleStore.Agg;
import com.yuanyuan.aftersale.application.ReturnFlow.InspectInput;
import com.yuanyuan.aftersale.domain.AftersaleTransitions;
import com.yuanyuan.aftersale.domain.ReturnFollowUpRules;
import com.yuanyuan.aftersale.domain.TimeoutAction;
import com.yuanyuan.aftersale.domain.TimeoutRules.Rule;
import com.yuanyuan.aftersale.infrastructure.AftersaleRows.GiftRow;
import com.yuanyuan.aftersale.infrastructure.AftersaleRows.OrderRow;
import com.yuanyuan.aftersale.infrastructure.AftersaleRows.ReturnShipmentRow;
import com.yuanyuan.common.job.JobRound;
import com.yuanyuan.cs.api.Priority;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * 节点超时处理（设计“超时自动处理”、专题“超时与定时任务”）：扫 node_deadline_at（idx_status_deadline，游标翻页、每轮限量），
 * 逐单在独立事务内读时判定后按 aftersale_timeout_config 执行；动作与人工操作走同一个领域方法，以 SYSTEM 身份记日志。
 * 告警 / 转客服不迁移状态，处理后清空节点截止时间（避免每分钟重复）。处理失败的单按间隔退避重试（变更 iteration-5 #839）。另负责补偿：未发出的退款、未建出的补发单。
 */
@Component
class AftersaleTimeoutService {

    private static final Logger log = LoggerFactory.getLogger(AftersaleTimeoutService.class);

    /** 失败后的重试间隔（分钟，逗号分隔；第 N 次失败用第 N 个，用完沿用最后一个）与告警次数，都可在运行参数里调（变更 iteration-5 #839）。 */
    static final String RETRY_BACKOFF_KEY = "aftersale.timeout.retry-backoff-minutes";

    static final String DEFAULT_RETRY_BACKOFF = "5,15,60,240";
    static final String ALERT_AFTER_KEY = "aftersale.timeout.alert-after-failures";
    static final int DEFAULT_ALERT_AFTER = 5;

    private final AftersaleSupport s;
    private final AftersaleStore store;
    private final AftersaleFlow flow;
    private final TimeoutConfigs timeouts;

    AftersaleTimeoutService(AftersaleSupport s, AftersaleStore store, AftersaleFlow flow, TimeoutConfigs timeouts) {
        this.s = s;
        this.store = store;
        this.flow = flow;
        this.timeouts = timeouts;
    }

    /** @return 本轮处理的单数 */
    int scan(int maxPerRun) {
        LocalDateTime now = s.nowUtc();
        LocalDateTime afterDeadline = LocalDateTime.of(1970, 1, 1, 0, 0);
        String afterNo = "";
        int handled = 0;
        while (handled < maxPerRun) {
            List<OrderRow> due =
                    store.orders.dueForTimeout(now, afterDeadline, afterNo, Math.min(100, maxPerRun - handled));
            if (due.isEmpty()) {
                break;
            }
            for (OrderRow row : due) {
                JobRound.item();
                // 游标取扫描时的截止时间：处理后截止时间会被清空或顺延，不影响本轮翻页
                afterDeadline = row.nodeDeadlineAt;
                afterNo = row.aftersaleNo;
                int failedBefore = row.timeoutFailCount == null ? 0 : row.timeoutFailCount;
                try {
                    handle(row.aftersaleNo, false);
                    if (failedBefore > 0) {
                        store.orders.clearTimeoutFailed(row.aftersaleNo);
                    }
                } catch (RuntimeException e) {
                    JobRound.itemFailed();
                    backOff(row.aftersaleNo, failedBefore + 1, now, e);
                }
                handled++;
            }
        }
        return handled;
    }

    /**
     * 失败退避（变更 iteration-5 #839）：原来失败的单每分钟原样重试，一直失败就一直占每轮名额、每分钟一条 ERROR。
     * 记下失败次数与下次可重试时间，扫描在此之前跳过；达到告警次数才记 ERROR，之前记 WARN。记失败本身出错不影响其他单。
     */
    private void backOff(String no, int failures, LocalDateTime now, RuntimeException cause) {
        Duration wait = retryDelay(s.config.getString(RETRY_BACKOFF_KEY, DEFAULT_RETRY_BACKOFF), failures);
        try {
            store.orders.markTimeoutFailed(no, now.plus(wait));
        } catch (RuntimeException e) {
            log.error("aftersale timeout {} could not record failure: {}", no, e.toString());
        }
        if (failures >= s.config.getInt(ALERT_AFTER_KEY, DEFAULT_ALERT_AFTER)) {
            log.error(
                    "aftersale timeout {} failed {} times, next retry in {}: {}", no, failures, wait, cause.toString());
        } else {
            log.warn(
                    "aftersale timeout {} failed (attempt {}), next retry in {}: {}",
                    no,
                    failures,
                    wait,
                    cause.toString());
        }
    }

    /** 第 failures 次失败后的等待：取配置里第 failures 个（用完沿用最后一个）；配置写坏时用缺省表。 */
    static Duration retryDelay(String configured, int failures) {
        List<Long> minutes = parseMinutes(configured);
        if (minutes.isEmpty()) {
            minutes = parseMinutes(DEFAULT_RETRY_BACKOFF);
        }
        int i = Math.min(Math.max(failures, 1), minutes.size()) - 1;
        return Duration.ofMinutes(minutes.get(i));
    }

    private static List<Long> parseMinutes(String csv) {
        List<Long> out = new java.util.ArrayList<>();
        for (String part : (csv == null ? "" : csv).split(",")) {
            try {
                long m = Long.parseLong(part.trim());
                if (m <= 0) {
                    return List.of();
                }
                out.add(m);
            } catch (NumberFormatException e) {
                return List.of();
            }
        }
        return out;
    }

    /** 处理一张单的超时；force = 管理后台按单号重放（不校验截止时间）。返回执行的动作，未执行为空。 */
    String handle(String no, boolean force) {
        return s.txNew(st -> {
            Agg a = store.lock(no);
            AftersaleStatus status = a.status();
            if (AftersaleTransitions.isFinal(status)) {
                return null;
            }
            Instant deadline = AftersaleSupport.instant(a.o.nodeDeadlineAt);
            if (!force && (deadline == null || deadline.isAfter(s.now()) || Boolean.TRUE.equals(a.o.disputeHold))) {
                return null;
            }
            Optional<Rule> rule = timeouts.match(a.o.type, status.name(), a.o.subNode);
            if (rule.isEmpty()) {
                return null;
            }
            // 未识别的动作按告警处理（与旧实现的 default 分支一致）：宁可转人工，也不误自动同意 / 关闭
            TimeoutAction action = TimeoutAction.parse(rule.get().action()).orElse(TimeoutAction.ALERT);
            switch (action) {
                case CLOSE ->
                    flow.closer.close(a, "TIMEOUT", Actor.SYSTEM, AftersaleAction.TIMEOUT, "Closed on timeout");
                case AUTO_APPROVE -> {
                    return autoApprove(a, status);
                }
                case AUTO_INSPECT_PASS -> {
                    return autoInspectPass(a, status);
                }
                case TRANSFER_TO_CS -> {
                    return transferToCs(a, status);
                }
                case ALERT -> { // 告警并升级客服组长，不自动同意
                    return alert(a, no, status);
                }
            }
            return action.name();
        });
    }

    /** 超时自动同意：只对待审核单（否则转客服）；退运费为 null 按未收到货 / 丢件规则。 */
    private String autoApprove(Agg a, AftersaleStatus status) {
        if (status != AftersaleStatus.WAIT_SELLER_AUDIT) {
            return transfer(a, "AFTERSALE_TRANSFER");
        }
        // 退运费为 null：丢件 3 天未选默认退款时按未收到货 / 丢件规则退运费（E27）
        flow.approve(
                a,
                null,
                null,
                a.o.returnMethod == null ? null : ReturnMethod.valueOf(a.o.returnMethod),
                null,
                false,
                false,
                Actor.SYSTEM,
                "Approved automatically on timeout");
        return TimeoutAction.AUTO_APPROVE.name();
    }

    /** 超时自动验收通过：只对待卖家收货且无风险标记的单（否则转客服），赠品按已退回、货按残次入库待复核。 */
    private String autoInspectPass(Agg a, AftersaleStatus status) {
        if (status != AftersaleStatus.WAIT_SELLER_RECEIVE || a.o.riskFlag != null) {
            return transfer(a, "AFTERSALE_TRANSFER");
        }
        Map<Long, Boolean> gifts = new HashMap<>();
        for (GiftRow g : a.gifts) {
            gifts.put(g.giftItemId, true);
        }
        // 未人工验收：退款，货按残次入库待复核（不直接回补可售，变更 #91）
        flow.returns.inspect(
                a,
                new InspectInput(
                        InspectResult.RESELLABLE,
                        "Auto-approved: not inspected within 3 business days",
                        List.of(),
                        List.of(),
                        gifts,
                        null,
                        Actor.SYSTEM));
        return TimeoutAction.AUTO_INSPECT_PASS.name();
    }

    /** 超时转客服：退货在途超时只转一次（与在途扫描共用标记），拦截中按拦截失败来源，其余按售后转客服。 */
    private String transferToCs(Agg a, AftersaleStatus status) {
        if (status != AftersaleStatus.INTERCEPTING && "IN_TRANSIT".equals(a.o.subNode)) {
            // 退货在途超时：与 return_shipment 在途扫描共用“已转过”标记，只转一次（E29，#712）
            if (overdueReturn(a)) {
                return TimeoutAction.TRANSFER_TO_CS.name();
            }
            ReturnShipmentRow r = a.shipment;
            // 强制重放（在途截止未到）：照旧转客服并写同一标记；已转过或已签收只清节点
            if (r != null
                    && r.overdueCaseAt == null
                    && r.signedAt == null
                    && r.inspectedAt == null
                    && store.misc.markOverdueCase(r.id, s.nowUtc()) == 1) {
                return transfer(a, IN_TRANSIT_CASE);
            }
            return clearNode(a);
        }
        String source = status == AftersaleStatus.INTERCEPTING ? "INTERCEPT_FAILED" : "AFTERSALE_TRANSFER";
        return transfer(a, source);
    }

    /** 超时告警：记日志、开 P2 客服工单（升级组长）并清节点截止，不自动同意。 */
    private String alert(Agg a, String no, AftersaleStatus status) {
        log.error("aftersale {} overdue at {} ({})", no, status, a.o.subNode);
        store.log(no, Actor.SYSTEM, AftersaleAction.TIMEOUT, null, null, "Overdue, escalated", null, false);
        flow.closer.openCase(a, "AFTERSALE_TRANSFER", "Aftersale review overdue", Priority.P2);
        store.touchNode(a, a.o.subNode, null);
        return TimeoutAction.ALERT.name();
    }

    private String transfer(Agg a, String sourceType) {
        store.log(
                a.no(),
                Actor.SYSTEM,
                AftersaleAction.TIMEOUT,
                null,
                null,
                "Transferred to customer service",
                null,
                false);
        flow.closer.openCase(a, sourceType, ReturnFollowUpRules.transferSubject(a.status(), a.o.subNode), Priority.P2);
        store.touchNode(a, a.o.subNode, null);
        return TimeoutAction.TRANSFER_TO_CS.name();
    }

    private String clearNode(Agg a) {
        store.touchNode(a, a.o.subNode, null);
        return TimeoutAction.TRANSFER_TO_CS.name();
    }

    static final String IN_TRANSIT_CASE = "RETURN_IN_TRANSIT";

    /**
     * 退货在途超时扫描（E29，变更 iteration-5 #712；设计 07 §3.3“退货在途超过 14 天无签收转客服核实（可走承运商理赔），不自动退款”）：
     * 按 return_shipment.idx_in_transit 游标翻页、每轮限量，扫 in_transit_deadline_at 已过、未签收、未转过客服的退货，不限售后单状态——
     * 首扫即退后售后单已 REFUNDED，节点超时扫不到它，钱已退、货未回只能靠这里跟进。逐单独立事务锁内复核后转客服，售后单不迁移状态。
     * 随 aftersale.timeout 每分钟执行（不单设任务：与节点超时同锁、同心跳，手动执行同一入口）。
     *
     * @return 本轮转客服的单数
     */
    int scanOverdueReturns(int maxPerRun) {
        LocalDateTime now = s.nowUtc();
        LocalDateTime afterDeadline = LocalDateTime.of(1970, 1, 1, 0, 0);
        long afterId = 0L;
        int scanned = 0;
        int transferred = 0;
        while (scanned < maxPerRun) {
            List<ReturnShipmentRow> due =
                    store.misc.overdueInTransit(now, afterDeadline, afterId, Math.min(100, maxPerRun - scanned));
            if (due.isEmpty()) {
                break;
            }
            for (ReturnShipmentRow r : due) {
                JobRound.item();
                afterDeadline = r.inTransitDeadlineAt;
                afterId = r.id;
                scanned++;
                try {
                    Boolean done = s.txNew(st -> overdueReturn(store.lock(r.aftersaleNo)));
                    if (Boolean.TRUE.equals(done)) {
                        transferred++;
                    }
                } catch (RuntimeException e) {
                    JobRound.itemFailed();
                    log.error("aftersale {} overdue return transfer failed: {}", r.aftersaleNo, e.toString());
                }
            }
        }
        return transferred;
    }

    /**
     * 锁内复核并转客服 RETURN_IN_TRANSIT（只转一次：overdue_case_at 条件更新）。首扫即退已退款的单在工单标题标明“已退款、货未到仓”。
     * 处于在途节点的单同时清空节点截止时间。
     *
     * @return 本次转了客服
     */
    boolean overdueReturn(Agg a) {
        ReturnShipmentRow r = a.shipment;
        if (r == null
                || !ReturnFollowUpRules.inTransitOverdue(
                        a.status(),
                        AftersaleSupport.instant(r.inTransitDeadlineAt),
                        AftersaleSupport.instant(r.signedAt),
                        AftersaleSupport.instant(r.inspectedAt),
                        AftersaleSupport.instant(r.overdueCaseAt),
                        s.now())) {
            return false;
        }
        if (store.misc.markOverdueCase(r.id, s.nowUtc()) == 0) {
            return false;
        }
        boolean refunded = ReturnFlow.refundedOrRefunding(a);
        store.log(
                a.no(),
                Actor.SYSTEM,
                AftersaleAction.RETURN_OVERDUE,
                null,
                null,
                refunded
                        ? "Return not received at warehouse after refund; transferred to customer service"
                        : "Return not received at warehouse in time; transferred to customer service",
                null,
                false);
        flow.closer.openCase(a, IN_TRANSIT_CASE, ReturnFollowUpRules.overdueSubject(refunded), Priority.P2);
        if ("IN_TRANSIT".equals(a.o.subNode) && a.o.nodeDeadlineAt != null) {
            store.touchNode(a, a.o.subNode, null);
        }
        return true;
    }

    /** 补偿：提交后回调中断导致的未发出退款、卡在处理中的人工重试退款与未建出的补发单。 */
    int compensate() {
        LocalDateTime before = s.nowUtc().minusMinutes(2);
        int n = 0;
        for (String no : store.orders.undispatchedRefunds(before, 50)) {
            JobRound.item();
            try {
                flow.refund.dispatch(no);
                n++;
            } catch (RuntimeException e) {
                JobRound.itemFailed();
                log.error("aftersale {} refund dispatch failed: {}", no, e.toString());
            }
        }
        // 退货面单购买失败的退避重试（E28，变更 iteration-5 #711）
        n += flow.returns.retryDueLabels(50);
        // 人工重试退款卡在处理中（占位后、调支付前进程退出）：按支付侧退款单推进（变更 iteration-4 #241）
        n += flow.refundRetries.reconcileStuckRetries(50);
        for (String no : store.orders.pendingReships(before, 50)) {
            JobRound.item();
            try {
                flow.reships.reship(no);
                n++;
            } catch (RuntimeException e) {
                JobRound.itemFailed();
                log.error("aftersale {} reship failed: {}", no, e.toString());
            }
        }
        return n;
    }
}
