package com.yuanyuan.settlement.application;

import com.yuanyuan.common.BizException;
import com.yuanyuan.common.Money;
import com.yuanyuan.common.i18n.MessageText;
import com.yuanyuan.common.model.CooperationMode;
import com.yuanyuan.common.site.SiteContext;
import com.yuanyuan.events.payment.DisputeClosed;
import com.yuanyuan.events.trade.OrderClosed;
import com.yuanyuan.settlement.api.SettlementError;
import com.yuanyuan.settlement.domain.ClearingRules;
import com.yuanyuan.settlement.domain.Journal;
import com.yuanyuan.settlement.domain.PostingRules;
import com.yuanyuan.settlement.domain.SellerPostingRules;
import com.yuanyuan.settlement.infrastructure.RecognitionMapper;
import com.yuanyuan.settlement.infrastructure.RecognitionMapper.RecognitionRow;
import com.yuanyuan.trade.api.DisputeLossQueryApi;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.Currency;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.modulith.events.ApplicationModuleListener;
import org.springframework.stereotype.Component;

/**
 * 拒付败诉或接受的业务侧凭证（资金与结算 §5“拒付败诉”；变更 iteration-4 #47）。现金侧（拒付开立、胜诉返还、拒付费）由 PayFlowRecorded 记账
 * （{@link PostingRules#forPayFlow}），本监听只处理 DisputeClosed：
 *
 * <ul>
 *   <li>WON：不记（返还走 DISPUTE_REVERSAL 流水）
 *   <li>LOST / ACCEPTED：税额取交易拒付台账上的拆分（交易结案时按子单剩余额用 pricing-core DisputeSplit 算一次，{@link DisputeLossQueryApi}），
 *       与交易提交给税务引擎的冲回逐分一致，已部分退款的子单不会重复冲回已退的税（变更 #47 修订）；
 *       借 DISPUTE_LOSS（拒付金额 − 税）、SALES_TAX_PAYABLE（税），贷 DISPUTE_HOLD（拒付金额）；凭证 DISPUTE / 拒付号，以来源 eventId 幂等
 *   <li>拒付没有父单号：税额记 0、整笔记 DISPUTE_LOSS 并告警，由财务按税务冲回记录手工调整
 * </ul>
 * 一期自营无清分，DisputeOpened 不需要记账（二期在此把清分置 HELD）。
 *
 * <p>迭代 4 收尾（变更 iteration-4 #130）：败诉 / 接受后交易取消整笔扣回的未出库子单并发 OrderClosed（reason = DISPUTE_LOST）——
 * 该子单剩余合同负债（入账 − 确认前退款 − 已冲销；尚未转收入）借 DEFERRED_REVENUE 贷 DISPUTE_LOSS，台账记 dispute_reversed，
 * 合同负债冲为 0。拒付损失凭证仍按拒付金额全额记，货未发的部分由本凭证冲回，两张凭证不重复。凭证 DISPUTE / 子单号，以来源 eventId 幂等。
 */
@Component
class DisputeLedgerListener {

    private static final Logger log = LoggerFactory.getLogger(DisputeLedgerListener.class);

    private final LedgerService ledger;
    private final RecognitionMapper recognitions;
    private final DisputeLossQueryApi disputeLoss;
    private final Clock clock;
    private final ClearingService clearing;

    DisputeLedgerListener(
            LedgerService ledger,
            RecognitionMapper recognitions,
            DisputeLossQueryApi disputeLoss,
            Clock clock,
            ClearingService clearing) {
        this.ledger = ledger;
        this.recognitions = recognitions;
        this.disputeLoss = disputeLoss;
        this.clock = clock;
        this.clearing = clearing;
    }

    @ApplicationModuleListener
    void on(DisputeClosed e) {
        if (!"LOST".equals(e.outcome()) && !"ACCEPTED".equals(e.outcome())) {
            return;
        }
        Money tax = taxShare(e.disputeNo(), e.parentOrderNo(), e.amount());
        ledger.post(PostingRules.forDisputeLost(e.disputeNo(), e.eventId(), e.occurredAt(), e.amount(), tax)
                .withBizCode(ledger.bizCodeOf(e.bizCode(), e.parentOrderNo())));
    }

    @ApplicationModuleListener
    void on(OrderClosed e) {
        if (!"DISPUTE_LOST".equals(e.reason()) || !e.wasPaid()) {
            return;
        }
        RecognitionRow r = recognitions.lock(e.bizNo());
        if (r == null) {
            throw new BizException(
                    SettlementError.SETTLE_EVENT_OUT_OF_ORDER,
                    MessageText.variant(SettlementError.SETTLE_EVENT_OUT_OF_ORDER, "order", e.bizNo()));
        }
        if (r.recognizedAt != null) {
            // 已转收入说明已出库：交易不会以 DISPUTE_LOST 关闭已出库子单，出现即数据异常
            log.error("dispute-lost close on recognized order, manual adjustment required: order={}", r.orderNo);
            return;
        }
        BigDecimal left = nz(r.deferredBooked).subtract(nz(r.refundedBefore)).subtract(nz(r.disputeReversed));
        if (left.signum() < 0) {
            throw new BizException(
                    SettlementError.SETTLE_REFUND_EXCEEDS_BOOKED,
                    MessageText.variant(SettlementError.SETTLE_REFUND_EXCEEDS_BOOKED, "order", r.orderNo));
        }
        CooperationMode mode = CooperationMode.orSelf(r.cooperationMode);
        List<ClearingRules.Entry> reversed =
                mode == CooperationMode.SELF ? List.of() : ClearingRules.disputeCancel(clearing.balances(r.orderNo));
        Journal j = !mode.platformIsSeller()
                ? SellerPostingRules.forDisputeCancel(
                        r.orderNo, r.sellerId, e.eventId(), e.occurredAt(), ClearingService.totals(reversed))
                : PostingRules.forDisputeCancelReversal(
                        r.orderNo, e.eventId(), e.occurredAt(), money(left, r.currency));
        if (j == null || !ledger.post(j.withBizCode(ledger.bizCodeOf(e.bizCode(), r.orderNo)))) {
            return; // 余额为 0 或重复事件
        }
        if (!reversed.isEmpty()) {
            clearing.save(
                    new ClearingService.Owner(r.sellerId, r.orderNo, r.parentOrderNo, r.deliveredAt),
                    r.orderNo,
                    e.eventId(),
                    reversed);
        }
        r.disputeReversed = nz(r.disputeReversed).add(left);
        if (recognitions.update(r, LocalDateTime.ofInstant(clock.instant(), ZoneOffset.UTC)) == 0) {
            throw new IllegalStateException("recognition row changed concurrently: " + r.orderNo);
        }
    }

    private static BigDecimal nz(BigDecimal v) {
        return v == null ? BigDecimal.ZERO : v;
    }

    /**
     * 冲回 SALES_TAX_PAYABLE 的税额：取交易的拆分（按子单剩余额，台账已结案时读台账；变更 iteration-4 #47 修订），与交易提交给税务引擎的冲回逐分一致。
     */
    Money taxShare(String disputeNo, String parentOrderNo, Money amount) {
        if (parentOrderNo == null) {
            log.error(
                    "dispute loss without parent order, tax not reversed in ledger, manual adjustment required: dispute={}",
                    disputeNo);
            return Money.zero(amount.currency());
        }
        return disputeLoss.lostTax(disputeNo, parentOrderNo, amount);
    }

    private static Money money(BigDecimal v, String currency) {
        return Money.of(v, Currency.getInstance(currency == null ? SiteContext.currencyCode() : currency));
    }
}
