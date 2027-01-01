package com.yuanyuan.fulfillment.application;

import com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper;
import com.yuanyuan.common.BizException;
import com.yuanyuan.common.event.ConsumedEventGuard;
import com.yuanyuan.events.trade.OrderClosed;
import com.yuanyuan.fulfillment.api.DeliveryStatus;
import com.yuanyuan.fulfillment.api.FulfillmentApi.InterceptCommand;
import com.yuanyuan.fulfillment.api.FulfillmentApi.InterceptResultView;
import com.yuanyuan.fulfillment.api.FulfillmentApi.ReshipCommand;
import com.yuanyuan.fulfillment.api.FulfillmentApi.ReshipView;
import com.yuanyuan.fulfillment.api.FulfillmentApi.UpdateReceiverCommand;
import com.yuanyuan.fulfillment.api.FulfillmentApi.UpdateReceiverResult;
import com.yuanyuan.fulfillment.api.FulfillmentError;
import com.yuanyuan.fulfillment.infrastructure.DeliveryItemRow;
import com.yuanyuan.fulfillment.infrastructure.DeliveryOrderRow;
import java.math.BigDecimal;
import java.util.List;
import org.springframework.modulith.events.ApplicationModuleListener;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/**
 * 发货单控制（售后与交易同步调用，履约不反查售后）：拦截、售后暂停 / 恢复、补发、改地址、风控复核解除、已付关单取消。
 * 作废面单统一经 {@link VoidService}（事务内登记，提交后调用渠道）。
 *
 * <p>本类是入口（事务、售后暂停、风控解除、已付关单监听）；拦截在 {@link DeliveryIntercepts}，改地址在 {@link ReceiverUpdates}，
 * 补发在 {@link DeliveryReships}，扣减后整理在 {@link DeliverySettler}（iteration-5 #886）。
 */
@Component
class DeliveryControl {

    private final FulfillmentStore s;
    private final ShipmentProgress progress;
    private final ConsumedEventGuard guard;
    private final DeliverySettler settler;
    private final DeliveryIntercepts interceptor;
    private final ReceiverUpdates receivers;
    private final DeliveryReships reships;

    private final PickupDesk pickups;
    private final InstantDesk instants;

    DeliveryControl(
            FulfillmentStore s,
            ShipmentProgress progress,
            ConsumedEventGuard guard,
            DeliverySettler settler,
            DeliveryIntercepts interceptor,
            ReceiverUpdates receivers,
            DeliveryReships reships,
            PickupDesk pickups,
            InstantDesk instants) {
        this.pickups = pickups;
        this.instants = instants;
        this.s = s;
        this.progress = progress;
        this.guard = guard;
        this.settler = settler;
        this.interceptor = interceptor;
        this.receivers = receivers;
        this.reships = reships;
    }

    /** 见 {@link DeliveryIntercepts#intercept}。 */
    @Transactional
    InterceptResultView intercept(InterceptCommand cmd) {
        return interceptor.intercept(cmd);
    }

    /** 见 {@link DeliveryIntercepts#resolveSupplierCancel}。 */
    @Transactional
    void resolveSupplierCancel(String requestNo, String deliveryNo, List<SupplierCancelLine> lines) {
        interceptor.resolveSupplierCancel(requestNo, deliveryNo, lines);
    }

    /** 供应链回报的一行取消结果。 */
    record SupplierCancelLine(long itemId, int quantity, boolean success) {}

    /** 见 {@link DeliverySettler#settleAfterCut}。 */
    List<String> settleAfterCut(DeliveryOrderRow d, String terminal) {
        return settler.settleAfterCut(d, terminal);
    }

    /** 见 {@link DeliverySettler#relabelAt}。 */
    java.time.LocalDateTime relabelAt(DeliveryOrderRow d) {
        return settler.relabelAt(d);
    }

    @Transactional
    void hold(String aftersaleNo, String orderNo, List<Long> itemIds) {
        for (DeliveryOrderRow d : s.deliveriesOf(orderNo)) {
            if (!FulfillmentStore.INTERCEPTABLE.contains(d.status) || d.aftersaleHold != null) {
                continue;
            }
            boolean hit = itemIds == null
                    || itemIds.isEmpty()
                    || s.items(d.deliveryNo).stream().anyMatch(i -> itemIds.contains(i.itemId));
            if (hit) {
                s.deliveries.update(
                        null,
                        new UpdateWrapper<DeliveryOrderRow>()
                                .set("aftersale_hold", aftersaleNo)
                                .set("updated_at", s.nowLdt())
                                .setSql("version = version + 1")
                                .eq("delivery_no", d.deliveryNo)
                                .isNull("aftersale_hold"));
            }
        }
    }

    @Transactional
    void release(String aftersaleNo, String orderNo) {
        for (DeliveryOrderRow d : s.deliveriesOf(orderNo)) {
            if (!aftersaleNo.equals(d.aftersaleHold)) {
                continue;
            }
            UpdateWrapper<DeliveryOrderRow> u = new UpdateWrapper<DeliveryOrderRow>()
                    .set("aftersale_hold", null)
                    .set("updated_at", s.nowLdt())
                    .setSql("version = version + 1")
                    .eq("delivery_no", d.deliveryNo)
                    .eq("aftersale_hold", aftersaleNo);
            if (DeliveryStatus.PENDING_LABEL.name().equals(d.status)
                    && d.autoLabelAt == null
                    && d.labelFailReason == null) {
                u.set("auto_label_at", relabelAt(d));
            }
            s.deliveries.update(null, u);
            pickups.restartHold(d.deliveryNo);
            instants.resume(d.deliveryNo);
        }
    }

    /** 见 {@link ReceiverUpdates#modifiable}。 */
    @Transactional(readOnly = true)
    boolean modifiable(String orderNo) {
        return receivers.modifiable(orderNo);
    }

    /** 见 {@link ReceiverUpdates#updateReceiver}。 */
    @Transactional
    UpdateReceiverResult updateReceiver(UpdateReceiverCommand cmd) {
        return receivers.updateReceiver(cmd);
    }

    @Transactional
    void releaseRiskHold(long sellerId, String deliveryNo) {
        DeliveryOrderRow d = s.ownedDelivery(sellerId, deliveryNo);
        if (!Boolean.TRUE.equals(d.riskHold)) {
            return;
        }
        UpdateWrapper<DeliveryOrderRow> u = new UpdateWrapper<DeliveryOrderRow>()
                .set("risk_hold", 0)
                .set("updated_at", s.nowLdt())
                .setSql("version = version + 1")
                .eq("delivery_no", deliveryNo)
                // 按读到的版本条件更新：是否补自动打单时间取决于读到的状态（变更 iteration-5 #852）
                .eq("risk_hold", 1)
                .eq("version", d.version);
        if (DeliveryStatus.PENDING_LABEL.name().equals(d.status)
                && d.autoLabelAt == null
                && d.labelFailReason == null) {
            u.set("auto_label_at", relabelAt(d));
        }
        if (s.deliveries.update(null, u) == 0 && Boolean.TRUE.equals(s.ownedDelivery(sellerId, deliveryNo).riskHold)) {
            throw new BizException(FulfillmentError.FUL_STATE_INVALID);
        }
    }

    /** 见 {@link DeliveryReships#reship}。 */
    @Transactional
    ReshipView reship(ReshipCommand cmd) {
        return reships.reship(cmd);
    }

    /** 子单关闭（OrderClosed，wasPaid = true，如全额退款后的关闭）：未出库的数量全部取消、作废面单，重算子单。 */
    @ApplicationModuleListener
    void on(OrderClosed e) {
        if (!e.wasPaid() || !guard.firstTime(e.eventId(), "fulfillment.orderClosed")) {
            return;
        }
        for (DeliveryOrderRow d : s.deliveriesOf(e.bizNo())) {
            if (!FulfillmentStore.INTERCEPTABLE.contains(d.status)) {
                continue;
            }
            DeliveryOrderRow locked = s.deliveryForUpdate(d.deliveryNo);
            for (DeliveryItemRow i : s.items(locked.deliveryNo)) {
                BigDecimal left = FulfillmentStore.remaining(i);
                if (left.signum() > 0) {
                    s.deliveryItems.update(
                            null,
                            new UpdateWrapper<DeliveryItemRow>()
                                    .setSql("intercepted_quantity = intercepted_quantity + {0}", left)
                                    .eq("id", i.id));
                }
            }
            settleAfterCut(locked, DeliveryStatus.CANCELLED.name());
        }
        progress.recompute(e.bizNo());
    }
}
