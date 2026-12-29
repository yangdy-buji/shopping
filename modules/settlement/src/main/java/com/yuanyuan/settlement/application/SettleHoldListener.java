package com.yuanyuan.settlement.application;

import com.yuanyuan.common.id.IdGenerator;
import com.yuanyuan.common.model.CooperationMode;
import com.yuanyuan.events.aftersale.AftersaleClosed;
import com.yuanyuan.events.aftersale.AftersaleCreated;
import com.yuanyuan.events.aftersale.AftersaleRefunded;
import com.yuanyuan.events.aftersale.AftersaleReshipped;
import com.yuanyuan.events.payment.DisputeClosed;
import com.yuanyuan.events.payment.DisputeOpened;
import com.yuanyuan.events.trade.OrderClosed;
import com.yuanyuan.events.trade.OrderCompleted;
import com.yuanyuan.settlement.domain.PostingRules;
import com.yuanyuan.settlement.infrastructure.RecognitionMapper;
import com.yuanyuan.settlement.infrastructure.RecognitionMapper.RecognitionRow;
import com.yuanyuan.settlement.infrastructure.SellerBillMapper;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import org.springframework.modulith.events.ApplicationModuleListener;
import org.springframework.stereotype.Component;

/**
 * 第三方商家货款的暂停与放款时点（资金与结算 §4.1；iteration-5 #1064）。
 *
 * <ul>
 *   <li>售后从建单到终态（退款、补发、关闭）期间，该子单不进结算单；拒付从开立起整个父单暂停，胜诉才自动解除，败诉或接受记下金额，由运营决定由谁承担（#1069）
 *   <li>建立与解除可能乱序到达：以（类型，单号）唯一，先到的解除直接写成已解除
 *   <li>没有签收记录就完成或关闭的已付款订单，按完成 / 关闭时间定放款时点，否则清分永远等不到出账
 * </ul>
 */
@Component
class SettleHoldListener {

    static final String AFTERSALE = "AFTERSALE";
    static final String DISPUTE = "DISPUTE";

    private final SellerBillMapper bills;
    private final RecognitionMapper recognitions;
    private final ClearingService clearing;
    private final IdGenerator ids;
    private final Clock clock;

    SettleHoldListener(
            SellerBillMapper bills,
            RecognitionMapper recognitions,
            ClearingService clearing,
            IdGenerator ids,
            Clock clock) {
        this.bills = bills;
        this.recognitions = recognitions;
        this.clearing = clearing;
        this.ids = ids;
        this.clock = clock;
    }

    @ApplicationModuleListener
    void on(AftersaleCreated e) {
        if (e.sellerId() != PostingRules.SELF_SELLER_ID) {
            bills.openHold(ids.nextId(), AFTERSALE, e.aftersaleNo(), e.orderNo(), "", now());
        }
    }

    @ApplicationModuleListener
    void on(AftersaleRefunded e) {
        if (e.sellerId() != PostingRules.SELF_SELLER_ID) {
            releaseAftersale(e.aftersaleNo(), e.orderNo(), "REFUNDED");
        }
    }

    @ApplicationModuleListener
    void on(AftersaleReshipped e) {
        if (e.sellerId() != PostingRules.SELF_SELLER_ID) {
            releaseAftersale(e.aftersaleNo(), e.orderNo(), "RESHIPPED");
        }
    }

    @ApplicationModuleListener
    void on(AftersaleClosed e) {
        // 事件不带商家：有暂停就解除；没有时只给第三方订单登记，防止建单事件晚到后又暂停
        if (bills.releaseHoldByRef(AFTERSALE, e.aftersaleNo(), "CLOSED", null, now()) == 0
                && thirdParty(recognitions.find(e.orderNo()))) {
            releaseAftersale(e.aftersaleNo(), e.orderNo(), "CLOSED");
        }
    }

    @ApplicationModuleListener
    void on(DisputeOpened e) {
        if (hasThirdParty(e.parentOrderNo())) {
            bills.openHold(ids.nextId(), DISPUTE, e.disputeNo(), "", e.parentOrderNo(), now());
        }
    }

    @ApplicationModuleListener
    void on(DisputeClosed e) {
        if (!hasThirdParty(e.parentOrderNo())) {
            return;
        }
        if ("WON".equals(e.outcome())) {
            bills.releaseHold(ids.nextId(), DISPUTE, e.disputeNo(), "", e.parentOrderNo(), "WON", now());
        } else if (e.amount() != null) {
            bills.disputeLost(
                    ids.nextId(),
                    e.disputeNo(),
                    e.parentOrderNo(),
                    e.amount().amount(),
                    e.amount().currency().getCurrencyCode(),
                    now());
        }
    }

    @ApplicationModuleListener
    void on(OrderCompleted e) {
        schedule(e.bizNo(), e.sellerId(), e.completedAt() == null ? e.occurredAt() : e.completedAt());
    }

    @ApplicationModuleListener
    void on(OrderClosed e) {
        if (e.wasPaid()) {
            schedule(e.bizNo(), e.sellerId(), e.occurredAt());
        }
    }

    /** 已签收的订单时点早已定下，schedule 只补空的。先锁台账行，与签收、退款监听串行。 */
    private void schedule(String orderNo, long sellerId, Instant at) {
        if (sellerId != PostingRules.SELF_SELLER_ID && thirdParty(recognitions.lock(orderNo))) {
            clearing.schedule(orderNo, LocalDateTime.ofInstant(at, ZoneOffset.UTC));
        }
    }

    private void releaseAftersale(String aftersaleNo, String orderNo, String reason) {
        bills.releaseHold(ids.nextId(), AFTERSALE, aftersaleNo, orderNo, "", reason, now());
    }

    private boolean hasThirdParty(String parentOrderNo) {
        return parentOrderNo != null
                && recognitions.listByParent(parentOrderNo).stream().anyMatch(SettleHoldListener::thirdParty);
    }

    private static boolean thirdParty(RecognitionRow r) {
        return r != null && CooperationMode.orSelf(r.cooperationMode) != CooperationMode.SELF;
    }

    private LocalDateTime now() {
        return LocalDateTime.ofInstant(clock.instant(), ZoneOffset.UTC);
    }
}
