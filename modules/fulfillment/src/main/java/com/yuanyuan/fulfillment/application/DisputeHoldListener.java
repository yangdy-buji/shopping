package com.yuanyuan.fulfillment.application;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper;
import com.yuanyuan.common.event.ConsumedEventGuard;
import com.yuanyuan.common.model.DeliveryBy;
import com.yuanyuan.events.payment.DisputeClosed;
import com.yuanyuan.events.payment.DisputeOpened;
import com.yuanyuan.fulfillment.api.DeliveryStatus;
import com.yuanyuan.fulfillment.infrastructure.DeliveryOrderRow;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.modulith.events.ApplicationModuleListener;
import org.springframework.stereotype.Component;

/**
 * 拒付拦截未出库发货（履约“订阅 DisputeOpened：拦截未出库发货单”；专题“交易状态机与钱货一致性”钱货互锁；变更 iteration-4 #45）：
 *
 * <ul>
 *   <li>DisputeOpened：父单下所有未出库发货单（待打单、商家待发、已打单、部分发货）置 dispute_hold = 拒付号；自动打单、人工打单、扫码出库、
 *       商家发货全部拒绝（与 aftersale_hold / risk_hold 同一组校验）；已打的面单保留（是否作废由运营决定），不再出库
 *   <li>DisputeClosed WON：解除该拒付号的暂停，待打单的恢复自动打单
 *   <li>LOST / ACCEPTED：保持（或补上）暂停——钱已被扣回，继续发货等于钱货两失。整笔扣回且未出库的子单由交易同步调 interceptDelivery 取消
 *       （发货单 INTERCEPTED、面单作废，变更 iteration-4 #130）；其余（部分拒付、部分出库、售后进行中）留在“拒付暂停”队列人工处理
 * </ul>
 */
@Component
class DisputeHoldListener {

    private static final Logger log = LoggerFactory.getLogger(DisputeHoldListener.class);

    private final FulfillmentStore s;
    private final ConsumedEventGuard guard;

    private final PickupDesk pickups;

    DisputeHoldListener(FulfillmentStore s, ConsumedEventGuard guard, PickupDesk pickups) {
        this.pickups = pickups;
        this.s = s;
        this.guard = guard;
    }

    @ApplicationModuleListener
    void on(DisputeOpened e) {
        if (!guard.firstTime(e.eventId(), "fulfillment.disputeOpened")) {
            return;
        }
        int held = hold(e.parentOrderNo(), e.disputeNo());
        log.warn("dispute hold: dispute={} parent={} deliveries={}", e.disputeNo(), e.parentOrderNo(), held);
    }

    private int hold(String parentOrderNo, String disputeNo) {
        int held = 0;
        for (DeliveryOrderRow d : deliveries(parentOrderNo)) {
            if (!FulfillmentStore.INTERCEPTABLE.contains(d.status) || d.disputeHold != null) {
                continue;
            }
            held += s.deliveries.update(
                    null,
                    new UpdateWrapper<DeliveryOrderRow>()
                            .set("dispute_hold", disputeNo)
                            .set("updated_at", s.nowLdt())
                            .setSql("version = version + 1")
                            .eq("delivery_no", d.deliveryNo)
                            .in("status", FulfillmentStore.INTERCEPTABLE)
                            .isNull("dispute_hold"));
        }
        return held;
    }

    @ApplicationModuleListener
    void on(DisputeClosed e) {
        if (!guard.firstTime(e.eventId(), "fulfillment.disputeClosed")) {
            return;
        }
        if (!"WON".equals(e.outcome())) {
            // 败诉 / 接受：未出库的发货单保持（或补上，如支付首次看到即已结案、未发 DisputeOpened）暂停
            hold(e.parentOrderNo(), e.disputeNo());
            long still = deliveries(e.parentOrderNo()).stream()
                    .filter(d -> FulfillmentStore.INTERCEPTABLE.contains(d.status) && d.disputeHold != null)
                    .count();
            if (still > 0) {
                // 交易会取消整笔扣回的未出库子单（DisputeLossCloser）；它转人工时另有告警
                log.warn(
                        "dispute {} closed as {} with {} unshipped deliveries on hold, trade cancels fully charged-back ones",
                        e.disputeNo(),
                        e.outcome(),
                        still);
            }
            return;
        }
        for (DeliveryOrderRow d : deliveries(e.parentOrderNo())) {
            if (!e.disputeNo().equals(d.disputeHold)) {
                continue;
            }
            UpdateWrapper<DeliveryOrderRow> u = new UpdateWrapper<DeliveryOrderRow>()
                    .set("dispute_hold", null)
                    .set("updated_at", s.nowLdt())
                    .setSql("version = version + 1")
                    .eq("delivery_no", d.deliveryNo)
                    .eq("dispute_hold", e.disputeNo());
            if (DeliveryStatus.PENDING_LABEL.name().equals(d.status)
                    && d.labelFailReason == null
                    && d.deliveryBy == DeliveryBy.PLATFORM
                    && Boolean.TRUE.equals(s.setting(d.sellerId).autoLabelEnabled)) {
                u.set("auto_label_at", s.nowLdt());
            }
            s.deliveries.update(null, u);
            pickups.restartHold(d.deliveryNo);
        }
    }

    private List<DeliveryOrderRow> deliveries(String parentOrderNo) {
        if (parentOrderNo == null) {
            return List.of();
        }
        return s.deliveries.selectList(new QueryWrapper<DeliveryOrderRow>()
                .eq("parent_order_no", parentOrderNo)
                .orderByAsc("id"));
    }
}
