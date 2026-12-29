package com.yuanyuan.settlement.application;

import com.yuanyuan.common.BizException;
import com.yuanyuan.common.Money;
import com.yuanyuan.common.config.SysConfig;
import com.yuanyuan.common.event.ConsumedEventGuard;
import com.yuanyuan.common.i18n.MessageText;
import com.yuanyuan.common.model.CooperationMode;
import com.yuanyuan.common.model.FulfillmentType;
import com.yuanyuan.common.site.SiteContext;
import com.yuanyuan.events.aftersale.AftersaleRefunded;
import com.yuanyuan.events.cs.CompensationPaid;
import com.yuanyuan.events.fulfillment.FulfillmentSucceeded;
import com.yuanyuan.events.fulfillment.OrderDelivered;
import com.yuanyuan.events.fulfillment.OrderShipped;
import com.yuanyuan.events.fulfillment.ShippingLabelCharged;
import com.yuanyuan.events.trade.OrderAdjustmentRefunded;
import com.yuanyuan.settlement.api.RecognitionPoint;
import com.yuanyuan.settlement.api.SettlementError;
import com.yuanyuan.settlement.domain.ClearingRules;
import com.yuanyuan.settlement.domain.ClearingRules.Balance;
import com.yuanyuan.settlement.domain.ClearingRules.Entry;
import com.yuanyuan.settlement.domain.ClearingRules.EntryType;
import com.yuanyuan.settlement.domain.Journal;
import com.yuanyuan.settlement.domain.PostingRules;
import com.yuanyuan.settlement.domain.SellerPostingRules;
import com.yuanyuan.settlement.infrastructure.RecognitionMapper;
import com.yuanyuan.settlement.infrastructure.RecognitionMapper.RecognitionRow;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Currency;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.modulith.events.ApplicationModuleListener;
import org.springframework.stereotype.Component;

/**
 * 迭代 3 账本（资金与结算 §5；用户决定 #2；变更 iteration-3 #31、#102）：
 * <ul>
 *   <li>收入确认：子单首个发货（OrderShipped，allShipped）或签收（OrderDelivered）事件到达时按 sys_config settlement.revenue-recognition-point
 *       锁定确认时点；锁定为 SHIPPED 时发货（或晚到的签收）即确认，锁定为 DELIVERED 时签收确认。转收入金额 = 合同负债余额（入账 − 确认前退款），
 *       为 0 不出凭证。台账 ledger_revenue_recognition 与凭证同事务；付款凭证尚未入账（事件乱序）抛 SETTLE_EVENT_OUT_OF_ORDER 由发布登记重试
 *   <li>退款：AftersaleRefunded / OrderAdjustmentRefunded 以本模块台账判定（已记转收入凭证 → 冲 SELF_REVENUE，否则冲 DEFERRED_REVENUE），事件的
 *       shippedBeforeRefund 不参与；冲减超过可冲余额 SETTLE_REFUND_EXCEEDS_BOOKED（消费失败告警）
 *   <li>面单费 ShippingLabelCharged、赔付 CompensationPaid 直接按规则出凭证（以 eventId 幂等）
 * </ul>
 * 第三方商家的订单按台账上快照的合作模式分别处理（多商家，变更 iteration-5 #1063）：联营的收入同自营，确认时另记应付商家的成本；平台入驻不记自营收入，
 * 退款从商家待结算与佣金冲回。两者都写清分明细 settle_entry。自营 COGS 见 {@link CogsLedgerListener}（变更 iteration-4 #400）。
 */
@Component
class RevenueLedgerListener {

    private static final Logger log = LoggerFactory.getLogger(RevenueLedgerListener.class);
    static final String POINT_KEY = "settlement.revenue-recognition-point";

    private final LedgerService ledger;
    private final RecognitionMapper recognitions;
    private final ConsumedEventGuard guard;
    private final SysConfig config;
    private final Clock clock;
    private final ClearingService clearing;

    RevenueLedgerListener(
            LedgerService ledger,
            RecognitionMapper recognitions,
            ConsumedEventGuard guard,
            SysConfig config,
            Clock clock,
            ClearingService clearing) {
        this.ledger = ledger;
        this.recognitions = recognitions;
        this.guard = guard;
        this.config = config;
        this.clock = clock;
        this.clearing = clearing;
    }

    RecognitionPoint configuredPoint() {
        String v = config.getString(POINT_KEY, "SHIPPED");
        try {
            return RecognitionPoint.valueOf(v.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            log.error("invalid {} = {}, fall back to SHIPPED", POINT_KEY, v);
            return RecognitionPoint.SHIPPED;
        }
    }

    @ApplicationModuleListener
    void on(OrderShipped e) {
        if (!e.allShipped() || !guard.firstTime(e.eventId(), "settlement.orderShipped")) {
            return;
        }
        RecognitionRow r = require(e.orderNo());
        if (r.shippedAt == null) {
            r.shippedAt = utc(e.shippedAt() == null ? e.occurredAt() : e.shippedAt());
        }
        progress(r, e.eventId(), e.shippedAt() == null ? e.occurredAt() : e.shippedAt(), e.bizCode());
    }

    @ApplicationModuleListener
    void on(OrderDelivered e) {
        if (!guard.firstTime(e.eventId(), "settlement.orderDelivered")) {
            return;
        }
        RecognitionRow r = require(e.orderNo());
        if (r.deliveredAt == null) {
            r.deliveredAt = utc(e.deliveredAt() == null ? e.occurredAt() : e.deliveredAt());
        }
        progress(r, e.eventId(), e.deliveredAt() == null ? e.occurredAt() : e.deliveredAt(), e.bizCode());
    }

    /**
     * 服务券 / 数字凭证发放完成（FulfillmentSucceeded，迭代 5 切片 5A，变更 iteration-5 #3）：发券 / 发放即交付，同时视为“发货”与“签收”，
     * 无论确认时点配置都在发放时转收入（服务券一期按发券确认，不按核销分期，见变更 #20 请用户确认）。
     */
    @ApplicationModuleListener
    void on(FulfillmentSucceeded e) {
        if (e.type() == FulfillmentType.PHYSICAL || !guard.firstTime(e.eventId(), "settlement.fulfillmentSucceeded")) {
            return;
        }
        RecognitionRow r = require(e.orderNo());
        Instant at = e.fulfilledAt() == null ? e.occurredAt() : e.fulfilledAt();
        if (r.shippedAt == null) {
            r.shippedAt = utc(at);
        }
        if (r.deliveredAt == null) {
            r.deliveredAt = utc(at);
        }
        progress(r, e.eventId(), at, e.bizCode());
    }

    /**
     * 锁定确认时点（首个相关事件到达时），满足即转收入；保存台账。eventBizCode 为触发事件（OrderShipped / OrderDelivered /
     * FulfillmentSucceeded，子单级）的业务身份，空时按子单号查（A7，platform-spi #61）。
     */
    private void progress(RecognitionRow r, String eventId, Instant at, String eventBizCode) {
        if (thirdParty(r) && r.deliveredAt != null) {
            clearing.schedule(r.orderNo, r.deliveredAt); // 只给还没定放款时点的清分
        }
        if (r.point == null) {
            r.point = configuredPoint().name();
        }
        boolean due = r.recognizedAt == null
                && (RecognitionPoint.SHIPPED.name().equals(r.point)
                        ? r.shippedAt != null || r.deliveredAt != null
                        : r.deliveredAt != null);
        if (due) {
            Currency cur = currency(r);
            Money amount =
                    Money.of(nz(r.deferredBooked).subtract(nz(r.refundedBefore)).subtract(nz(r.disputeReversed)), cur);
            if (amount.isNegative()) {
                throw new BizException(
                        SettlementError.SETTLE_REFUND_EXCEEDS_BOOKED,
                        MessageText.variant(SettlementError.SETTLE_REFUND_EXCEEDS_BOOKED, "order", r.orderNo));
            }
            Journal j = PostingRules.forRecognition(r.orderNo, eventId, at, amount);
            r.recognitionJournalNo =
                    j == null ? null : ledger.postNo(j.withBizCode(ledger.bizCodeOf(eventBizCode, r.orderNo)));
            r.recognized = amount.amount();
            r.recognizedAt = utc(at == null ? clock.instant() : at);
            bookConsignmentCost(r, eventId, at, eventBizCode);
        }
        save(r);
    }

    @ApplicationModuleListener
    void on(AftersaleRefunded e) {
        if (!guard.firstTime(e.eventId(), "settlement.aftersaleRefunded")) {
            return;
        }
        RecognitionRow r = require(e.orderNo());
        PostingRules.RefundBreakdown b = PostingRules.breakdown(e);
        Journal j;
        if (thirdParty(r)) {
            Map<Long, Balance> balances = clearing.balances(r.orderNo);
            List<Entry> refund = ClearingRules.refund(e, balances);
            Money giftForPlatform = ClearingRules.giftForPlatform(e, balances);
            Entry deduction = ClearingRules.deduction(e, giftForPlatform);
            List<Entry> entries = new ArrayList<>(refund);
            if (deduction != null) {
                entries.add(deduction);
            }
            clearing.save(owner(r), e.refundNo(), e.eventId(), entries);
            j = mode(r).platformIsSeller()
                    ? PostingRules.forAftersaleRefunded(
                            e, b, applyRefund(r, b.revenue().amount()))
                    : SellerPostingRules.forAftersaleRefunded(
                            e,
                            b,
                            ClearingService.totals(refund),
                            deduction == null ? Money.zero(SiteContext.currency()) : deduction.sellerAmount(),
                            giftForPlatform);
        } else {
            j = PostingRules.forAftersaleRefunded(
                    e, b, applyRefund(r, b.revenue().amount()));
        }
        if (j != null) {
            ledger.post(j.withBizCode(ledger.bizCodeOf(e.bizCode(), e.orderNo(), e.parentOrderNo())));
        }
        bookConsignmentCost(r, e.eventId(), e.occurredAt(), e.bizCode());
        save(r);
    }

    @ApplicationModuleListener
    void on(OrderAdjustmentRefunded e) {
        if (!guard.firstTime(e.eventId(), "settlement.adjustmentRefunded")) {
            return;
        }
        RecognitionRow r = require(e.bizNo());
        PostingRules.RefundBreakdown b = PostingRules.breakdown(e);
        List<Entry> refund = List.of();
        if (thirdParty(r)) {
            refund = ClearingRules.refund(e, clearing.balances(r.orderNo), SiteContext.currency());
            clearing.save(owner(r), e.refundNo(), e.eventId(), refund);
        }
        Journal j = mode(r).platformIsSeller()
                ? PostingRules.forAdjustmentRefunded(
                        e, b, applyRefund(r, b.revenue().amount()))
                : SellerPostingRules.forAdjustmentRefunded(
                        r.orderNo, r.sellerId, e.eventId(), e.occurredAt(), b, ClearingService.totals(refund));
        if (j != null) {
            ledger.post(j.withBizCode(ledger.bizCodeOf(null, e.bizNo(), e.parentOrderNo())));
        }
        bookConsignmentCost(r, e.eventId(), e.occurredAt(), e.bizCode());
        save(r);
    }

    /** 按台账判定冲收入还是冲合同负债，并校验不超过可冲余额；返回是否已确认。 */
    static boolean applyRefund(RecognitionRow r, BigDecimal revenue) {
        boolean recognized = r.recognizedAt != null;
        if (recognized) {
            BigDecimal left = nz(r.recognized).subtract(nz(r.refundedAfter));
            if (revenue.compareTo(left) > 0) {
                throw new BizException(
                        SettlementError.SETTLE_REFUND_EXCEEDS_BOOKED,
                        MessageText.variant(SettlementError.SETTLE_REFUND_EXCEEDS_BOOKED, "order", r.orderNo));
            }
            r.refundedAfter = nz(r.refundedAfter).add(revenue);
        } else {
            BigDecimal left =
                    nz(r.deferredBooked).subtract(nz(r.refundedBefore)).subtract(nz(r.disputeReversed));
            if (revenue.compareTo(left) > 0) {
                throw new BizException(
                        SettlementError.SETTLE_REFUND_EXCEEDS_BOOKED,
                        MessageText.variant(SettlementError.SETTLE_REFUND_EXCEEDS_BOOKED, "order", r.orderNo));
            }
            r.refundedBefore = nz(r.refundedBefore).add(revenue);
        }
        return recognized;
    }

    @ApplicationModuleListener
    void on(ShippingLabelCharged e) {
        Journal j = PostingRules.forShippingLabel(e);
        if (j != null) {
            // 退货面单（只有售后单号、没有订单号）查不到身份时留空，见变更 platform-spi #47
            boolean posted = ledger.post(j.withBizCode(ledger.bizCodeOf(null, e.orderNo())));
            if (posted && e.sellerId() != PostingRules.SELF_SELLER_ID) {
                Money fee = "VOID_REFUND".equals(e.chargeType()) ? e.amount().negate() : e.amount();
                saveFee(EntryType.FEE, e.sellerId(), e.orderNo(), e.packageNo(), e.eventId(), fee);
            }
        }
    }

    @ApplicationModuleListener
    void on(CompensationPaid e) {
        Journal j = PostingRules.forCompensation(e);
        if (j != null) {
            // 赔付单的身份由客服按工单 / 订单写进事件；没有订单的安抚赔付为空串
            boolean posted = ledger.post(j.withBizCode(ledger.bizCodeOf(e.bizCode(), e.orderNo())));
            if (posted && e.sellerId() != PostingRules.SELF_SELLER_ID && !"PLATFORM".equals(e.bearer())) {
                saveFee(EntryType.COMPENSATION, e.sellerId(), e.orderNo(), e.compensationNo(), e.eventId(), e.amount());
            }
        }
    }

    /** 商家承担的费用随订单一起放款结算；没有订单号（退货面单）的下次出账即扣。 */
    private void saveFee(EntryType type, long sellerId, String orderNo, String bizNo, String eventId, Money amount) {
        RecognitionRow r = orderNo == null || orderNo.isBlank() ? null : recognitions.lock(orderNo);
        clearing.save(
                r == null ? new ClearingService.Owner(sellerId, null, null, null) : owner(r),
                bizNo,
                eventId,
                List.of(ClearingRules.fee(type, amount)));
    }

    /**
     * 联营订单已确认收入后，把应付商家的货款记成本；退款使应付变化时只记差额。确认前的退款不记，确认时一次按净额记。
     */
    private void bookConsignmentCost(RecognitionRow r, String eventId, Instant at, String eventBizCode) {
        if (mode(r) != CooperationMode.CONSIGNMENT || r.recognizedAt == null) {
            return;
        }
        BigDecimal payable = clearing.goodsPayable(r.orderNo);
        Money delta = Money.of(payable.subtract(nz(r.costBooked)), currency(r));
        Journal j = SellerPostingRules.forConsignmentCost(r.orderNo, r.sellerId, eventId, at, delta);
        if (j != null) {
            ledger.post(j.withBizCode(ledger.bizCodeOf(eventBizCode, r.orderNo)));
            r.costBooked = payable;
        }
    }

    private static CooperationMode mode(RecognitionRow r) {
        return CooperationMode.orSelf(r.cooperationMode);
    }

    private static boolean thirdParty(RecognitionRow r) {
        return mode(r) != CooperationMode.SELF;
    }

    private static ClearingService.Owner owner(RecognitionRow r) {
        return new ClearingService.Owner(r.sellerId, r.orderNo, r.parentOrderNo, r.deliveredAt);
    }

    private RecognitionRow require(String orderNo) {
        RecognitionRow r = recognitions.lock(orderNo);
        if (r == null) {
            throw new BizException(
                    SettlementError.SETTLE_EVENT_OUT_OF_ORDER,
                    MessageText.variant(SettlementError.SETTLE_EVENT_OUT_OF_ORDER, "order", orderNo));
        }
        return r;
    }

    private void save(RecognitionRow r) {
        if (recognitions.update(r, utc(clock.instant())) == 0) {
            throw new IllegalStateException("recognition row changed concurrently: " + r.orderNo);
        }
    }

    private static Currency currency(RecognitionRow r) {
        return Currency.getInstance(r.currency == null ? SiteContext.currencyCode() : r.currency);
    }

    private static BigDecimal nz(BigDecimal v) {
        return v == null ? BigDecimal.ZERO : v;
    }

    private static LocalDateTime utc(Instant t) {
        return t == null ? null : LocalDateTime.ofInstant(t, ZoneOffset.UTC);
    }
}
