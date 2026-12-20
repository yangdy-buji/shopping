package com.yuanyuan.payment.application;

import com.yuanyuan.channel.payment.api.StandardEventType;
import com.yuanyuan.common.DomainEvent;
import com.yuanyuan.common.Money;
import com.yuanyuan.events.payment.DisputeClosed;
import com.yuanyuan.events.payment.DisputeOpened;
import com.yuanyuan.events.payment.EarlyFraudWarningReceived;
import com.yuanyuan.payment.application.ChannelEventProcessor.Data;
import com.yuanyuan.payment.domain.DisputeRules;
import com.yuanyuan.payment.domain.PaymentMappings;
import com.yuanyuan.payment.infrastructure.ChannelEventMapper;
import com.yuanyuan.payment.infrastructure.DisputeMapper;
import com.yuanyuan.payment.infrastructure.DisputeMapper.DisputeRow;
import com.yuanyuan.payment.infrastructure.PayOrderMapper;
import com.yuanyuan.payment.infrastructure.PayOrderRow;
import com.yuanyuan.payment.infrastructure.PayTransactionMapper;
import com.yuanyuan.payment.infrastructure.PayTransactionRow;
import java.time.LocalDateTime;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * 拒付与早期欺诈预警（支付“拒付”；资金与结算 §5 拒付分录；变更 iteration-4 #40–#44）。每个渠道事件一个 REQUIRES_NEW 事务，按渠道拒付号先建行再锁行推进，
 * 事件重复、乱序（如 closed 先于 created 到达）都只生效一次：
 *
 * <ul>
 *   <li>正式拒付（非 warning_* 问询）首次出现：记 pay_dispute、该笔交易 refund_hold = 1、发 DisputeOpened（问询转正式拒付时同样）；
 *       首次看到时已结案（closed 先于 created 到达）只发 DisputeClosed，不发 DisputeOpened（两者同事务发布时消费顺序不保证）
 *   <li>余额交易（扣款 / 返还 / 拒付费）逐笔记 pay_flow：扣款 DISPUTE（channel_ref = 拒付号，-1）、返还 DISPUTE_REVERSAL（+1）、
 *       拒付费 FEE（channel_ref = 余额交易号，付出 -1 / 退回 +1）；唯一键保证重放不重复，每条发 PayFlowRecorded（refBizType = DISPUTE）
 *   <li>结案：won → WON；lost → LOST（已复核接受的记 ACCEPTED），败诉 / 接受累加 dispute_lost_amount；同一交易无其他进行中的拒付才解除 refund_hold；
 *       发 DisputeClosed（只对发过 DisputeOpened 的拒付）
 *   <li>问询（warning_needs_response / warning_under_review）只记录、不扣款不暂停不发事件；warning_closed → INQUIRY_CLOSED
 *   <li>早期欺诈预警：pay_fraud_warning 按预警号去重，首次发 EarlyFraudWarningReceived（由交易判断取消或转人工；退款仍只由售后发起）
 * </ul>
 * 交易找不到（事件先于本地记录渠道单号）返回 TXN_NOT_FOUND，由渠道事件重试任务再处理。
 */
@Component
class DisputeProcessor {

    private static final Logger log = LoggerFactory.getLogger(DisputeProcessor.class);

    enum Outcome {
        TXN_NOT_FOUND,
        RECORDED,
        OPENED,
        UPDATED,
        CLOSED,
        DUPLICATE
    }

    private final PaySupport s;
    private final DisputeMapper disputes;
    private final PayTransactionMapper txns;
    private final PayOrderMapper orders;
    private final ChannelEventMapper flows;

    DisputeProcessor(
            PaySupport s,
            DisputeMapper disputes,
            PayTransactionMapper txns,
            PayOrderMapper orders,
            ChannelEventMapper flows) {
        this.flows = flows;
        this.s = s;
        this.disputes = disputes;
        this.txns = txns;
        this.orders = orders;
    }

    PayTransactionRow findTxn(Data d) {
        PayTransactionRow t =
                d.channelPaymentId() == null ? null : txns.findByChannelPayment(d.provider(), d.channelPaymentId());
        if (t == null && d.channelChargeId() != null) {
            t = txns.findByCharge(d.provider(), d.channelChargeId());
        }
        return t;
    }

    Outcome onEarlyFraudWarning(Data d) {
        PayTransactionRow t = findTxn(d);
        if (t == null || d.warningId() == null) {
            return Outcome.TXN_NOT_FOUND;
        }
        return s.tx(st -> {
            PayOrderRow o = orders.findByPayNo(t.payNo);
            int n = disputes.insertWarningIgnore(
                    s.ids.nextId(),
                    d.provider(),
                    d.warningId(),
                    t.payNo,
                    t.txnNo,
                    o.parentOrderNo,
                    d.fraudType(),
                    s.nowUtc());
            if (n == 0) {
                return Outcome.DUPLICATE;
            }
            s.publisher.publishEvent(new EarlyFraudWarningReceived(
                    DomainEvent.newEventId(),
                    d.warningId(),
                    s.now(),
                    t.payNo,
                    o.parentOrderNo,
                    t.txnNo,
                    d.warningId(),
                    d.fraudType(),
                    buyer(o),
                    bizCode(o)));
            log.warn("early fraud warning: pay={} txn={} type={}", t.payNo, t.txnNo, d.fraudType());
            return Outcome.RECORDED;
        });
    }

    Outcome onDispute(Data d) {
        PayTransactionRow t = findTxn(d);
        if (t == null || d.channelDisputeId() == null) {
            return Outcome.TXN_NOT_FOUND;
        }
        return s.tx(st -> apply(d, t));
    }

    private Outcome apply(Data d, PayTransactionRow t) {
        // 先锁交易行：同一笔交易上一张拒付结案与另一张开立并发时，结案方数“进行中的拒付”读不到对方未提交的行，
        // 会在对方开立之后把 refund_hold 清零（全局 review 2026-12-19 C-07）。锁序：交易行 → 拒付行。
        txns.lockByTxnNo(t.txnNo);
        PayOrderRow o = orders.findByPayNo(t.payNo);
        LocalDateTime now = s.nowUtc();
        Money amount = d.amount() != null ? d.amount() : PaymentMappings.money(t.amount, t.currency);
        boolean created = disputes.insertIgnore(newRow(d, t, o, amount, now)) == 1;
        DisputeRow r = disputes.lockByChannel(d.provider(), d.channelDisputeId());

        // 1) 正式拒付首次出现：暂停退款并发 DisputeOpened
        boolean opened = openIfFormal(d, t, o, r, amount, now);
        // 2) 资金流水（问询不扣款）
        if (!r.inquiry) {
            recordFunds(d, r, o, amount);
        }
        // 3) 字段与状态
        boolean wasFinal = DisputeRules.isFinal(r.status);
        mergeChannelFields(d, r, now);
        disputes.update(r, now);
        // 4) 结案：累加扣回、解除暂停、发 DisputeClosed
        if (!wasFinal && DisputeRules.isFinal(r.status) && !"INQUIRY_CLOSED".equals(r.status)) {
            close(t, r, o, now);
            return Outcome.CLOSED;
        }
        if (opened) {
            return Outcome.OPENED;
        }
        return created ? Outcome.RECORDED : Outcome.UPDATED;
    }

    /** 新行：先记“未发事件”的状态（问询或正式拒付的进行中状态），结案在 {@link #mergeChannelFields} 统一推进。 */
    private DisputeRow newRow(Data d, PayTransactionRow t, PayOrderRow o, Money amount, LocalDateTime now) {
        DisputeRow fresh = new DisputeRow();
        fresh.id = s.ids.nextId();
        fresh.disputeNo = s.no("DP");
        fresh.payNo = t.payNo;
        fresh.txnNo = t.txnNo;
        fresh.parentOrderNo = o.parentOrderNo;
        fresh.provider = d.provider();
        fresh.connectionId = t.connectionId; // 拒付所属连接取原交易（平台 SPI 计划 M5）
        fresh.channelDisputeId = d.channelDisputeId();
        fresh.channelChargeId = d.channelChargeId() != null ? d.channelChargeId() : t.channelChargeId;
        fresh.amount = amount.amount();
        fresh.currency = amount.currency().getCurrencyCode();
        fresh.reason = d.disputeReason();
        fresh.status = DisputeRules.openStatus(d.disputeStatus());
        fresh.channelStatus = d.disputeStatus();
        fresh.inquiry = true; // 未发 DisputeOpened 前一律视为问询，openIfFormal 首次确认正式拒付时翻转并发事件
        fresh.evidenceDueBy = PaymentMappings.utc(d.evidenceDueBy());
        fresh.openedAt = now;
        fresh.createdAt = now;
        fresh.updatedAt = now;
        return fresh;
    }

    /**
     * 正式拒付（非问询）首次出现：refund_hold = 1 并发 DisputeOpened，返回是否已发。首次看到时已结案（closed 先于 created 到达）只翻转标记、
     * 不发 DisputeOpened：同一事务发布的两个事件在各消费方异步处理、顺序不保证，Closed 先于 Opened 被处理会让暂停无法解除。
     */
    private boolean openIfFormal(
            Data d, PayTransactionRow t, PayOrderRow o, DisputeRow r, Money amount, LocalDateTime now) {
        String channelStatus = d.disputeStatus();
        if (!Boolean.TRUE.equals(r.inquiry) || DisputeRules.isInquiry(channelStatus)) {
            return false;
        }
        r.inquiry = false;
        if (DisputeRules.isFinal(DisputeRules.target(channelStatus, r.acceptApprovedBy != null))) {
            log.warn("dispute first seen already closed: dispute={} status={}", r.disputeNo, channelStatus);
            return false;
        }
        txns.setRefundHold(t.txnNo, 1, now);
        s.publisher.publishEvent(new DisputeOpened(
                DomainEvent.newEventId(),
                r.disputeNo,
                s.now(),
                r.disputeNo,
                r.payNo,
                r.parentOrderNo,
                r.txnNo,
                amount,
                d.disputeReason() != null ? d.disputeReason() : r.reason,
                d.evidenceDueBy() != null ? d.evidenceDueBy() : PaymentMappings.instant(r.evidenceDueBy),
                buyer(o),
                bizCode(o)));
        log.warn("dispute opened: dispute={} pay={} txn={}", r.disputeNo, r.payNo, r.txnNo);
        return true;
    }

    /** 合并渠道最新字段并推进本地状态；已终态不再迁移（重放或乱序的旧事件不能把结案改回进行中）。 */
    private static void mergeChannelFields(Data d, DisputeRow r, LocalDateTime now) {
        String channelStatus = d.disputeStatus();
        if (channelStatus != null) {
            r.channelStatus = channelStatus;
        }
        if (d.disputeReason() != null) {
            r.reason = d.disputeReason();
        }
        if (d.evidenceDueBy() != null) {
            r.evidenceDueBy = PaymentMappings.utc(d.evidenceDueBy());
        }
        if (d.amount() != null) {
            r.amount = d.amount().amount();
        }
        String target = DisputeRules.target(channelStatus, r.acceptApprovedBy != null);
        if (!DisputeRules.isFinal(r.status) && target != null && !target.equals(r.status)) {
            r.status = target;
            if (DisputeRules.isFinal(target)) {
                r.closedAt = now;
            }
        }
    }

    /** 正式拒付结案：败诉 / 接受累加 dispute_lost_amount；同一交易无其他进行中拒付才解除 refund_hold；发 DisputeClosed。 */
    private void close(PayTransactionRow t, DisputeRow r, PayOrderRow o, LocalDateTime now) {
        Money closedAmount = PaymentMappings.money(r.amount, r.currency);
        if (DisputeRules.isLoss(r.status)) {
            txns.addDisputeLost(t.txnNo, closedAmount.amount(), now);
        }
        if (disputes.countOpenByTxn(t.txnNo) == 0) {
            txns.setRefundHold(t.txnNo, 0, now);
        }
        s.publisher.publishEvent(new DisputeClosed(
                DomainEvent.newEventId(),
                r.disputeNo,
                s.now(),
                r.disputeNo,
                r.payNo,
                r.parentOrderNo,
                r.txnNo,
                r.status,
                closedAmount,
                bizCode(o)));
        log.warn("dispute closed: dispute={} outcome={}", r.disputeNo, r.status);
    }

    /** 支付单的业务身份（平台 SPI A4）；支付单缺失时为空串。 */
    static String bizCode(PayOrderRow o) {
        return o == null || o.bizCode == null ? "" : o.bizCode;
    }

    /** 买家付款的付款人 id（用户模块记拒付风险）；其他付款方为空。 */
    static Long buyer(PayOrderRow o) {
        return o != null && "BUYER".equals(o.payerType) && o.userId != null && o.userId > 0 ? o.userId : null;
    }

    /** 余额交易逐笔记流水；渠道没给余额交易明细时按事件类型兜底（扣款 / 返还各一条，按拒付号唯一）。 */
    private void recordFunds(Data d, DisputeRow r, PayOrderRow o, Money amount) {
        boolean any = false;
        for (Data.Funds f : d.funds() == null ? List.<Data.Funds>of() : d.funds()) {
            any = true;
            if (f.amount() != null && !f.amount().isZero()) {
                boolean out = f.amount().isNegative();
                flow(out ? "DISPUTE" : "DISPUTE_REVERSAL", out ? -1 : 1, abs(f.amount()), r.channelDisputeId, f, r, o);
            }
            if (f.fee() != null && !f.fee().isZero()) {
                flow("FEE", f.fee().isNegative() ? 1 : -1, abs(f.fee()), f.balanceTxnId(), f, r, o);
            }
        }
        if (!any) {
            StandardEventType type = ChannelEventProcessor.typeOf(d.type());
            if (type == StandardEventType.DISPUTE_FUNDS_WITHDRAWN || type == StandardEventType.DISPUTE_OPENED) {
                flow("DISPUTE", -1, amount, r.channelDisputeId, null, r, o);
            } else if (type == StandardEventType.DISPUTE_FUNDS_REINSTATED) {
                flow("DISPUTE_REVERSAL", 1, amount, r.channelDisputeId, null, r, o);
            } else if (type == StandardEventType.DISPUTE_CLOSED && "lost".equals(d.disputeStatus())) {
                // closed 先于 created 到达且没有余额交易明细：败诉必然已扣款
                flow("DISPUTE", -1, amount, r.channelDisputeId, null, r, o);
            } else if (type == StandardEventType.DISPUTE_CLOSED
                    && "won".equals(d.disputeStatus())
                    && flows.flowsByPayNo(r.payNo).stream()
                            .anyMatch(x -> "DISPUTE".equals(x.type) && r.channelDisputeId.equals(x.channelRef))) {
                flow("DISPUTE_REVERSAL", 1, amount, r.channelDisputeId, null, r, o);
            }
        }
    }

    private void flow(
            String type, int direction, Money amount, String channelRef, Data.Funds f, DisputeRow r, PayOrderRow o) {
        s.recordFlow(
                type,
                direction,
                amount,
                r.provider,
                channelRef,
                f == null ? null : f.balanceTxnId(),
                r.payNo,
                o.parentOrderNo,
                r.disputeNo,
                "DISPUTE",
                r.disputeNo,
                bizCode(o));
    }

    private static Money abs(Money m) {
        return m.isNegative() ? m.negate() : m;
    }
}
