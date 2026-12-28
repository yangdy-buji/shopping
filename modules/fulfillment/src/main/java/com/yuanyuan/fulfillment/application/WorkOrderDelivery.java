package com.yuanyuan.fulfillment.application;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper;
import com.yuanyuan.common.BizException;
import com.yuanyuan.fulfillment.api.DeliveryStatus;
import com.yuanyuan.fulfillment.api.FulfillmentError;
import com.yuanyuan.fulfillment.infrastructure.DeliveryOrderRow;
import com.yuanyuan.fulfillment.infrastructure.ServiceWorkOrderRow;
import java.time.Instant;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * 服务工单（履约“上门服务履约”）：送装一体的发货单：服务方到仓提货、上门结束后签收或改走快递。
 *
 * <p>写操作按 version 条件更新，影响 0 行即并发冲突（FUL_WORK_ORDER_STATE）；事务由调用方（{@link ServiceAppointmentService} 等）提供。
 */
@Component
class WorkOrderDelivery {

    private static final Logger log = LoggerFactory.getLogger(WorkOrderDelivery.class);

    private final WorkOrderStore store;
    private final ShipmentProgress progress;
    private final FulfillmentStore s;

    WorkOrderDelivery(WorkOrderStore store, ShipmentProgress progress, FulfillmentStore s) {
        this.store = store;
        this.progress = progress;
        this.s = s;
    }

    /** 服务方到仓提货：建无运单包裹并按扫码出库走（同步调库存 ship、发 PackageShipped、OrderShipped）。幂等。 */
    void providerPickup(String deliveryNo, long providerId) {
        DeliveryOrderRow d = s.deliveryForUpdate(deliveryNo);
        if (DeliveryStatus.SHIPPED.name().equals(d.status)
                || DeliveryStatus.DELIVERED.name().equals(d.status)) {
            return;
        }
        if (!DeliveryStatus.PENDING_PROVIDER_PICKUP.name().equals(d.status)
                || d.aftersaleHold != null
                || Boolean.TRUE.equals(d.riskHold)
                || d.disputeHold != null) {
            throw new BizException(FulfillmentError.FUL_STATE_INVALID);
        }
        boolean ours =
                store.orders.selectList(new QueryWrapper<ServiceWorkOrderRow>().eq("delivery_no", deliveryNo)).stream()
                        .anyMatch(w -> Long.valueOf(providerId).equals(w.providerId));
        if (!ours) {
            throw new BizException(FulfillmentError.FUL_STATE_INVALID);
        }
        Instant now = s.now();
        String packageNo = progress.insertUntrackedPackage(d, "provider", now);
        if (packageNo == null) {
            throw new BizException(FulfillmentError.FUL_STATE_INVALID);
        }
        s.deliveries.update(
                null,
                new UpdateWrapper<DeliveryOrderRow>()
                        .set("service_provider_id", providerId)
                        .set("updated_at", s.nowLdt())
                        .eq("delivery_no", deliveryNo));
        progress.shipPackage(packageNo, now);
    }

    /**
     * 工单终结后的送装发货单：全部送装工单终结时——已提货的视为签收（完工或安装失败，商品都留给买家，专题“增值服务”）；
     * 未提货的改走快递（设计未覆盖：工单取消或失败而主商品未退款时，商品仍要送到买家，主流电商改由常规配送，变更 iteration-5 #124）。
     */
    void afterVisitEnded(ServiceWorkOrderRow r, Instant at) {
        if (r.deliveryNo == null) {
            return;
        }
        boolean allEnded =
                store
                        .orders
                        .selectList(new QueryWrapper<ServiceWorkOrderRow>().eq("delivery_no", r.deliveryNo))
                        .stream()
                        .allMatch(w -> WorkOrderStore.status(w).terminal());
        if (!allEnded) {
            return;
        }
        DeliveryOrderRow d = s.deliveryForUpdate(r.deliveryNo);
        if (DeliveryStatus.SHIPPED.name().equals(d.status)) {
            progress.deliverUntracked(d, at);
        } else if (DeliveryStatus.PENDING_PROVIDER_PICKUP.name().equals(d.status)) {
            s.deliveries.update(
                    null,
                    new UpdateWrapper<DeliveryOrderRow>()
                            .set("ship_mode", "CARRIER")
                            .set("status", DeliveryStatus.PENDING_LABEL.name())
                            .set("auto_label_at", FulfillmentStore.ldt(at))
                            .set("updated_at", s.nowLdt())
                            .setSql("version = version + 1")
                            .eq("delivery_no", d.deliveryNo)
                            .eq("status", DeliveryStatus.PENDING_PROVIDER_PICKUP.name()));
            log.info("provider delivery converted to carrier: delivery={}", d.deliveryNo);
        }
    }
}
