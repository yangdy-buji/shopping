package com.yuanyuan.settlement.application;

import com.yuanyuan.common.BizException;
import com.yuanyuan.common.Money;
import com.yuanyuan.common.model.CooperationMode;
import com.yuanyuan.settlement.api.OpsSettlementApi.DisputeCharge;
import com.yuanyuan.settlement.api.SettlementError;
import com.yuanyuan.settlement.domain.ClearingRules;
import com.yuanyuan.settlement.domain.ClearingRules.Entry;
import com.yuanyuan.settlement.domain.Journal;
import com.yuanyuan.settlement.domain.SellerPostingRules;
import com.yuanyuan.settlement.infrastructure.RecognitionMapper;
import com.yuanyuan.settlement.infrastructure.RecognitionMapper.RecognitionRow;
import com.yuanyuan.settlement.infrastructure.SellerBillMapper;
import com.yuanyuan.settlement.infrastructure.SellerBillMapper.LostDisputeRow;
import com.yuanyuan.trade.api.DisputeLossQueryApi;
import com.yuanyuan.trade.api.DisputeLossQueryApi.LostPart;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Currency;
import java.util.List;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/**
 * 拒付败诉由商家承担（iteration-5 #1069）。拒付损失在败诉时已整笔记在 DISPUTE_LOSS（{@link DisputeLedgerListener}），这里把已发货子单里商家的份额冲回来；
 * 没发货的子单在败诉取消时已经冲回，不再重复。
 */
@Component
class DisputeChargeService {

    private final SellerBillMapper bills;
    private final RecognitionMapper recognitions;
    private final ClearingService clearing;
    private final LedgerService ledger;
    private final DisputeLossQueryApi disputeLoss;
    private final Clock clock;

    DisputeChargeService(
            SellerBillMapper bills,
            RecognitionMapper recognitions,
            ClearingService clearing,
            LedgerService ledger,
            DisputeLossQueryApi disputeLoss,
            Clock clock) {
        this.bills = bills;
        this.recognitions = recognitions;
        this.clearing = clearing;
        this.ledger = ledger;
        this.disputeLoss = disputeLoss;
        this.clock = clock;
    }

    @Transactional
    List<DisputeCharge> charge(String disputeNo, String reason, long operatorId) {
        LostDisputeRow d = bills.lockDispute(disputeNo);
        if (d == null) {
            throw new BizException(SettlementError.SETTLE_HOLD_NOT_FOUND);
        }
        if (d.lostAmount == null) {
            throw new BizException(SettlementError.SETTLE_DISPUTE_NOT_LOST);
        }
        Instant now = clock.instant();
        LocalDateTime nowUtc = LocalDateTime.ofInstant(now, ZoneOffset.UTC);
        List<DisputeCharge> out = new ArrayList<>();
        Money lost = Money.of(d.lostAmount, Currency.getInstance(d.currency));
        for (LostPart p : disputeLoss.lostParts(disputeNo, d.parentOrderNo, lost).stream()
                .sorted(Comparator.comparing(LostPart::orderNo))
                .toList()) {
            DisputeCharge c = charge(disputeNo, p, now, nowUtc);
            if (c != null) {
                out.add(c);
            }
        }
        bills.releaseHoldByRef(SettleHoldListener.DISPUTE, disputeNo, reason, operatorId, nowUtc);
        return out;
    }

    private DisputeCharge charge(String disputeNo, LostPart p, Instant now, LocalDateTime nowUtc) {
        RecognitionRow r = recognitions.lock(p.orderNo());
        CooperationMode mode = r == null ? CooperationMode.SELF : CooperationMode.orSelf(r.cooperationMode);
        if (mode == CooperationMode.SELF || r.recognizedAt == null) {
            return null;
        }
        List<Entry> entries = ClearingRules.disputeCharge(
                clearing.balances(r.orderNo), p.amount().minus(p.tax()));
        if (entries.isEmpty()) {
            return null;
        }
        String source = "settlement:dispute-charge:" + disputeNo + ":" + r.orderNo;
        ClearingRules.Totals t = ClearingService.totals(entries);
        Journal j = mode.platformIsSeller()
                ? SellerPostingRules.forConsignmentCost(r.orderNo, r.sellerId, source, now, t.sellerAmount())
                : SellerPostingRules.forDisputeCancel(r.orderNo, r.sellerId, source, now, t);
        if (j != null) {
            ledger.post(j.withBizCode(ledger.bizCodeOf(null, r.orderNo)));
        }
        clearing.save(
                new ClearingService.Owner(r.sellerId, r.orderNo, r.parentOrderNo, r.deliveredAt),
                r.orderNo,
                source,
                entries);
        if (mode.platformIsSeller() && r.costBooked != null) {
            r.costBooked = r.costBooked.add(t.sellerAmount().amount());
            if (recognitions.update(r, nowUtc) == 0) {
                throw new IllegalStateException("recognition row changed concurrently: " + r.orderNo);
            }
        }
        return new DisputeCharge(r.sellerId, r.orderNo, t.sellerAmount().negate());
    }
}
