package com.yuanyuan.settlement.application;

import com.yuanyuan.common.BizException;
import com.yuanyuan.common.Money;
import com.yuanyuan.common.config.SysConfig;
import com.yuanyuan.common.i18n.MessageText;
import com.yuanyuan.common.id.IdGenerator;
import com.yuanyuan.common.site.SiteContext;
import com.yuanyuan.events.trade.OrderPaid;
import com.yuanyuan.settlement.api.SettlementError;
import com.yuanyuan.settlement.domain.ClearingRules;
import com.yuanyuan.settlement.domain.ClearingRules.Balance;
import com.yuanyuan.settlement.domain.ClearingRules.Entry;
import com.yuanyuan.settlement.domain.ClearingRules.EntryType;
import com.yuanyuan.settlement.infrastructure.ClearingMapper;
import com.yuanyuan.settlement.infrastructure.ClearingMapper.EntryRow;
import com.yuanyuan.settlement.infrastructure.ClearingMapper.RuleRow;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.Currency;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Component;

/**
 * 清分明细的读写（资金与结算 §3，多商家，变更 iteration-5 #1063）。由记账监听在同一事务里调用：先锁子单的收入台账行，再读余额、写清分，
 * 所以同一子单的退款与拒付不会并发冲减。
 */
@Component
class ClearingService {

    static final String RELEASE_DAYS_KEY = "settlement.release-days";

    private final ClearingMapper mapper;
    private final IdGenerator ids;
    private final SysConfig config;
    private final Clock clock;

    ClearingService(ClearingMapper mapper, IdGenerator ids, SysConfig config, Clock clock) {
        this.mapper = mapper;
        this.ids = ids;
        this.config = config;
        this.clock = clock;
    }

    /** 清分所属的商家与子单；与订单无关的费用单号为空。 */
    record Owner(long sellerId, String orderNo, String parentOrderNo, LocalDateTime deliveredAt) {}

    List<Entry> sale(OrderPaid e) {
        LocalDateTime at = utc(e.paidAt() == null ? e.occurredAt() : e.paidAt());
        return ClearingRules.sale(e, line -> {
            RuleRow r = mapper.effectiveRule(
                    e.sellerId(), line == null ? null : line.offerId(), line == null ? null : line.categoryId(), at);
            if (r == null) {
                throw new BizException(
                        SettlementError.SETTLE_COMMISSION_RULE_MISSING,
                        MessageText.variant(
                                SettlementError.SETTLE_COMMISSION_RULE_MISSING, "order", e.bizNo(), e.sellerId()));
            }
            return new ClearingRules.Rule(r.id, r.version, r.rate, r.minFee, Boolean.TRUE.equals(r.includeFreight));
        });
    }

    /** 该子单各行的销售清分与冲减后余额。 */
    Map<Long, Balance> balances(String orderNo) {
        Map<Long, Balance> out = new LinkedHashMap<>();
        for (EntryRow r : mapper.entriesOfOrder(orderNo)) {
            Currency cur = Currency.getInstance(r.currency);
            Money income = Money.of(r.sellerIncome, cur);
            Money subsidy = Money.of(r.platformSubsidy, cur);
            Money commission = Money.of(r.commission, cur);
            switch (EntryType.valueOf(r.entryType)) {
                case SALE ->
                    out.put(
                            r.itemId,
                            new Balance(
                                    r.itemId,
                                    income,
                                    commission,
                                    income,
                                    subsidy,
                                    commission,
                                    r.commissionRate,
                                    r.commissionRuleId,
                                    r.commissionRuleVersion));
                case REFUND, DISPUTE ->
                    out.computeIfPresent(
                            r.itemId,
                            (k, b) -> new Balance(
                                    b.itemId(),
                                    b.income(),
                                    b.commission(),
                                    b.incomeLeft().plus(income),
                                    b.subsidyLeft().plus(subsidy),
                                    b.commissionLeft().plus(commission),
                                    b.rate(),
                                    b.ruleId(),
                                    b.ruleVersion()));
                case DEDUCTION, FEE, COMPENSATION, ADJUSTMENT -> {
                    // 费用不影响销售余额
                }
            }
        }
        return out;
    }

    /** 联营订单当前应付商家的货款：销售、退款与退款扣款的合计，不含面单与赔付（它们各自记账）。 */
    BigDecimal goodsPayable(String orderNo) {
        return mapper.entriesOfOrder(orderNo).stream()
                .filter(r -> !EntryType.FEE.name().equals(r.entryType)
                        && !EntryType.COMPENSATION.name().equals(r.entryType))
                .map(r -> r.sellerAmount)
                .reduce(BigDecimal.ZERO, BigDecimal::add);
    }

    void save(Owner owner, String bizNo, String sourceEventId, List<Entry> entries) {
        LocalDateTime now = utc(clock.instant());
        LocalDateTime settleAt = settleAt(owner, now);
        for (Entry e : entries) {
            EntryRow r = new EntryRow();
            r.id = ids.nextId();
            r.entryNo = "SE" + r.id;
            r.sellerId = owner.sellerId();
            r.orderNo = owner.orderNo() == null ? "" : owner.orderNo();
            r.parentOrderNo = owner.parentOrderNo() == null ? "" : owner.parentOrderNo();
            r.itemId = e.itemId();
            r.entryType = e.type().name();
            r.bizNo = bizNo;
            r.sourceEventId = sourceEventId;
            r.sellerIncome = e.sellerIncome().amount();
            r.platformSubsidy = e.platformSubsidy().amount();
            r.commission = e.commission().amount();
            r.otherFee = e.otherFee().amount();
            r.sellerAmount = e.sellerAmount().amount();
            r.commissionRate = e.rate();
            r.commissionRuleId = e.ruleId();
            r.commissionRuleVersion = e.ruleVersion();
            r.currency = e.sellerIncome().currency().getCurrencyCode();
            r.status = "PENDING";
            r.settleAt = settleAt;
            r.createdAt = now;
            mapper.insertEntry(r);
        }
    }

    /** 与订单无关的费用（退货面单等）与调账不用等签收；没有签收记录但已关闭或完成的订单，沿用已定下的时点（#1064）。 */
    private LocalDateTime settleAt(Owner owner, LocalDateTime now) {
        if (owner.orderNo() == null) {
            return now;
        }
        return owner.deliveredAt() == null ? mapper.settleAtOfOrder(owner.orderNo()) : releaseAt(owner.deliveredAt());
    }

    void schedule(String orderNo, LocalDateTime deliveredAt) {
        mapper.schedule(orderNo, releaseAt(deliveredAt), utc(clock.instant()));
    }

    private LocalDateTime releaseAt(LocalDateTime deliveredAt) {
        return deliveredAt.plusDays(config.getInt(RELEASE_DAYS_KEY, 7));
    }

    static ClearingRules.Totals totals(List<Entry> entries) {
        return ClearingRules.Totals.of(entries, SiteContext.currency());
    }

    private static LocalDateTime utc(Instant t) {
        return LocalDateTime.ofInstant(t, ZoneOffset.UTC);
    }
}
