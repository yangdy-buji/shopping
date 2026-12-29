package com.yuanyuan.settlement.application;

import com.yuanyuan.common.BizException;
import com.yuanyuan.common.Money;
import com.yuanyuan.common.site.SiteContext;
import com.yuanyuan.events.payment.PayFlowRecorded;
import com.yuanyuan.settlement.api.SettlementError;
import com.yuanyuan.settlement.domain.ClearingRules.Entry;
import com.yuanyuan.settlement.domain.ClearingRules.EntryType;
import com.yuanyuan.settlement.domain.SellerPostingRules;
import com.yuanyuan.settlement.infrastructure.SellerBillMapper;
import com.yuanyuan.settlement.infrastructure.SellerBillMapper.BillRow;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import org.springframework.modulith.events.ApplicationModuleListener;
import org.springframework.stereotype.Component;

/**
 * 转给商家与撤回的入账（iteration-5 #1068），来源是支付的资金流水 SELLER_TRANSFER：转出时记账并把结算单改为已付款；撤回时记账并给商家记一笔调账，
 * 抵掉他欠平台的部分。以来源 eventId 幂等。
 */
@Component
class SellerPayoutListener {

    static final String FLOW = "SELLER_TRANSFER";

    private final SellerBillMapper bills;
    private final LedgerService ledger;
    private final ClearingService clearing;
    private final Clock clock;

    SellerPayoutListener(SellerBillMapper bills, LedgerService ledger, ClearingService clearing, Clock clock) {
        this.bills = bills;
        this.ledger = ledger;
        this.clearing = clearing;
        this.clock = clock;
    }

    @ApplicationModuleListener
    void on(PayFlowRecorded e) {
        if (!FLOW.equals(e.type())) {
            return;
        }
        BillRow b = bills.bill(e.refBizNo());
        if (b == null) {
            throw new BizException(SettlementError.SETTLE_BILL_NOT_FOUND);
        }
        boolean out = e.direction() < 0;
        if (!ledger.post(SellerPostingRules.forChannelTransfer(e, b.sellerId))) {
            return; // 重复事件
        }
        LocalDateTime now = LocalDateTime.ofInstant(clock.instant(), ZoneOffset.UTC);
        if (out) {
            if (bills.payoutDone(
                            b.billNo,
                            e.occurredAt().atZone(SiteContext.businessZone()).toLocalDate(),
                            e.channelRef(),
                            now)
                    == 0) {
                throw new BizException(SettlementError.SETTLE_BILL_STATE);
            }
            bills.settleEntries(b.billNo, now);
        } else {
            Money zero = Money.zero(e.amount().currency());
            clearing.save(
                    new ClearingService.Owner(b.sellerId, null, null, null),
                    b.billNo,
                    e.eventId(),
                    List.of(new Entry(
                            EntryType.ADJUSTMENT, 0, e.amount(), zero, zero, zero, BigDecimal.ZERO, null, null)));
        }
    }
}
