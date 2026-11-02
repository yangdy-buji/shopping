package com.yuanyuan.settlement.application;

import com.yuanyuan.common.Money;
import com.yuanyuan.events.payment.DisputeClosed;
import com.yuanyuan.pricing.core.DisputeSplit;
import com.yuanyuan.settlement.domain.PostingRules;
import com.yuanyuan.settlement.infrastructure.RecognitionMapper;
import com.yuanyuan.settlement.infrastructure.RecognitionMapper.RecognitionRow;
import java.math.BigDecimal;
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
 *   <li>LOST / ACCEPTED：父单下各子单按付款凭证的实付与应交税，用 pricing-core {@link DisputeSplit} 拆出税额（与交易 TaxProvider.reverse 同口径）；
 *       借 DISPUTE_LOSS（拒付金额 − 税）、SALES_TAX_PAYABLE（税），贷 DISPUTE_HOLD（拒付金额）；凭证 DISPUTE / 拒付号，以来源 eventId 幂等
 *   <li>台账没有父单口径（迭代 4 之前付款的子单，迁移无法回填父单号）：税额记 0、整笔记 DISPUTE_LOSS 并告警，由财务按税务冲回记录手工调整
 * </ul>
 * 一期自营无清分，DisputeOpened 不需要记账（二期在此把清分置 HELD）。
 */
@Component
class DisputeLedgerListener {

    private static final Logger log = LoggerFactory.getLogger(DisputeLedgerListener.class);

    private final LedgerService ledger;
    private final RecognitionMapper recognitions;

    DisputeLedgerListener(LedgerService ledger, RecognitionMapper recognitions) {
        this.ledger = ledger;
        this.recognitions = recognitions;
    }

    @ApplicationModuleListener
    void on(DisputeClosed e) {
        if (!"LOST".equals(e.outcome()) && !"ACCEPTED".equals(e.outcome())) {
            return;
        }
        Money tax = taxShare(e.parentOrderNo(), e.amount());
        ledger.post(PostingRules.forDisputeLost(e.disputeNo(), e.eventId(), e.occurredAt(), e.amount(), tax));
    }

    Money taxShare(String parentOrderNo, Money amount) {
        List<RecognitionRow> rows = parentOrderNo == null ? List.of() : recognitions.listByParent(parentOrderNo);
        List<DisputeSplit.Share> shares = rows.stream()
                .filter(r -> r.paidBooked != null && r.taxBooked != null)
                .map(r -> new DisputeSplit.Share(
                        r.orderNo, money(r.paidBooked, r.currency), money(r.taxBooked, r.currency)))
                .toList();
        if (shares.isEmpty() || shares.stream().allMatch(s -> s.paid().isZero())) {
            log.error(
                    "dispute loss without per-order basis, tax not reversed in ledger, manual adjustment required: parent={}",
                    parentOrderNo);
            return Money.zero(amount.currency());
        }
        return DisputeSplit.split(amount, shares).stream()
                .map(DisputeSplit.Part::tax)
                .reduce(Money.zero(amount.currency()), Money::plus);
    }

    private static Money money(BigDecimal v, String currency) {
        return Money.of(v, Currency.getInstance(currency == null ? "USD" : currency));
    }
}
