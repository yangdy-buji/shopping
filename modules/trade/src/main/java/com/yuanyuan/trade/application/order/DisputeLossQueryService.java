package com.yuanyuan.trade.application.order;

import com.yuanyuan.common.Money;
import com.yuanyuan.pricing.core.DisputeSplit;
import com.yuanyuan.trade.api.DisputeLossQueryApi;
import com.yuanyuan.trade.infrastructure.TradeOrderRow;
import java.util.Collection;
import java.util.List;
import org.springframework.stereotype.Service;

/** 结算取拒付税额（变更 iteration-4 #47 修订）：与交易台账、税务冲回同一拆分。 */
@Service
class DisputeLossQueryService implements DisputeLossQueryApi {

    private final OrderLines orders;
    private final DisputeShares shares;

    DisputeLossQueryService(OrderLines orders, DisputeShares shares) {
        this.orders = orders;
        this.shares = shares;
    }

    @Override
    public Money lostTax(String disputeNo, String parentOrderNo, Money amount) {
        return parts(disputeNo, parentOrderNo, amount).stream()
                .map(DisputeSplit.Part::tax)
                .reduce(Money.zero(amount.currency()), Money::plus);
    }

    @Override
    public List<LostPart> lostParts(String disputeNo, String parentOrderNo, Money amount) {
        return parts(disputeNo, parentOrderNo, amount).stream()
                .map(p -> new LostPart(p.key(), p.amount(), p.tax()))
                .toList();
    }

    private Collection<DisputeSplit.Part> parts(String disputeNo, String parentOrderNo, Money amount) {
        List<TradeOrderRow> subs = parentOrderNo == null
                ? List.of()
                : orders.ordersOf(parentOrderNo).stream()
                        .filter(o -> o.paidAt != null)
                        .toList();
        return shares.parts(disputeNo, amount, subs).values();
    }
}
