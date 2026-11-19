package com.yuanyuan.fulfillment.application;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper;
import com.yuanyuan.common.BizException;
import com.yuanyuan.common.event.ConsumedEventGuard;
import com.yuanyuan.events.supply.PurchaseOrderCancelResolved;
import com.yuanyuan.events.supply.PurchaseOrderDelayed;
import com.yuanyuan.events.supply.PurchaseOrderFailed;
import com.yuanyuan.events.supply.SupplierShipmentCreated;
import com.yuanyuan.events.supply.SupplierShipmentDelivered;
import com.yuanyuan.fulfillment.api.Direction;
import com.yuanyuan.fulfillment.api.TrackStatus;
import com.yuanyuan.fulfillment.domain.DelayPolicy;
import com.yuanyuan.fulfillment.infrastructure.DeliveryOrderRow;
import com.yuanyuan.fulfillment.infrastructure.PackageRow;
import java.math.BigDecimal;
import java.time.Duration;
import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.modulith.events.ApplicationModuleListener;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 直发发货单订阅供应链事件（平台 SPI 计划 S6 步骤 3、5、6；评审页 B8、B9），各自按 eventId 幂等（ConsumedEventGuard）：
 *
 * <ul>
 *   <li>{@code PurchaseOrderCancelResolved}（fulfillment.supplierCancel）：按行写拦截结果并发 InterceptResult（{@link DeliveryControl#resolveSupplierCancel}）
 *   <li>{@code SupplierShipmentCreated}（fulfillment.supplierShipment）：平台承运商编码非空时按包裹出库同一套逻辑推进（写包裹、库存 ship、PackageShipped、
 *       子单重算），提交后订阅轨迹；带旧运单号时改包裹运单号并重新订阅；承运商没映射上（编码为空）只登记待办 CARRIER_UNMAPPED，不推进
 *   <li>{@code SupplierShipmentDelivered}（fulfillment.supplierDelivered）：只在包裹出库 30 天仍无签收轨迹时按供应商报告推进签收（兜底）
 *   <li>{@code PurchaseOrderFailed}（fulfillment.supplierFailed）：OUT_OF_STOCK 登记新预计发货日（走现有 FTC 延迟通知）；所有原因置待办 supplier_issue
 *   <li>{@code PurchaseOrderDelayed}（fulfillment.supplierDelayed）：登记供应商给的新预计发货日（没给时按缺省顺延）
 * </ul>
 * 业务处理在独立事务里：确定性的业务错误（BizException）只记待办与告警、确认消费，不反复重投；其他异常照常回滚重投。
 */
@Component
class SupplierEventListener {

    private static final Logger log = LoggerFactory.getLogger(SupplierEventListener.class);
    /** 追踪多久无签收后才采信供应商的签收报告。 */
    static final Duration DELIVERED_FALLBACK = Duration.ofDays(30);

    private final FulfillmentStore s;
    private final ConsumedEventGuard guard;
    private final DeliveryControl control;
    private final SellerShipService ship;
    private final DelayService delays;
    private final TrackingService tracking;
    private final DropshipSupply dropship;
    private final TransactionTemplate requiresNew;

    SupplierEventListener(
            FulfillmentStore s,
            ConsumedEventGuard guard,
            DeliveryControl control,
            SellerShipService ship,
            DelayService delays,
            TrackingService tracking,
            DropshipSupply dropship,
            PlatformTransactionManager txm) {
        this.s = s;
        this.guard = guard;
        this.control = control;
        this.ship = ship;
        this.delays = delays;
        this.tracking = tracking;
        this.dropship = dropship;
        this.requiresNew = new TransactionTemplate(txm);
        this.requiresNew.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    @ApplicationModuleListener
    void on(PurchaseOrderCancelResolved e) {
        if (!guard.firstTime(e.eventId(), "fulfillment.supplierCancel")) {
            return;
        }
        safely(
                e.deliveryNo(),
                "CANCEL_RESULT_FAILED",
                () -> control.resolveSupplierCancel(
                        e.requestNo(),
                        e.deliveryNo(),
                        e.lines().stream()
                                .map(l -> new DeliveryControl.SupplierCancelLine(l.itemId(), l.quantity(), l.success()))
                                .toList()));
    }

    @ApplicationModuleListener
    void on(SupplierShipmentCreated e) {
        if (!guard.firstTime(e.eventId(), "fulfillment.supplierShipment")) {
            return;
        }
        if (e.carrierCode() == null || e.carrierCode().isBlank()) {
            // 供应链已开 CARRIER_UNMAPPED 工单；映射后由供应链重新回报
            markIssue(e.deliveryNo(), "CARRIER_UNMAPPED");
            log.warn(
                    "dropship shipment without platform carrier, waiting for mapping: delivery={} po={}",
                    e.deliveryNo(),
                    e.poNo());
            return;
        }
        safely(e.deliveryNo(), "SHIPMENT_FAILED", () -> recordShipment(e));
    }

    private void recordShipment(SupplierShipmentCreated e) {
        DeliveryOrderRow d = s.deliveryForUpdate(e.deliveryNo());
        if (!SupplierShipMode.isSupplier(d)) {
            log.warn("supplier shipment for a non-dropship delivery ignored: delivery={}", d.deliveryNo);
            return;
        }
        String carrier = e.carrierCode().trim().toUpperCase(Locale.ROOT);
        String trackingNo = e.trackingNo().trim().toUpperCase(Locale.ROOT);
        if (e.previousTrackingNo() != null && !e.previousTrackingNo().isBlank()) {
            PackageRow old = outboundPackage(d.deliveryNo, e.previousTrackingNo());
            if (old != null) {
                ship.replaceExternalTracking(old, carrier, trackingNo);
                dropship.count("ship", "TRACKING_REPLACED", d);
                log.info("dropship tracking replaced: delivery={} package={}", d.deliveryNo, old.packageNo);
                return;
            }
        }
        if (outboundPackage(d.deliveryNo, trackingNo) != null) {
            return; // 同一运单号重放
        }
        Map<Long, BigDecimal> open = new LinkedHashMap<>();
        s.items(d.deliveryNo).forEach(i -> {
            BigDecimal r = FulfillmentStore.remaining(i);
            if (r.signum() > 0) {
                open.put(i.itemId, r);
            }
        });
        Map<Long, BigDecimal> lines = new LinkedHashMap<>();
        if (e.lines() == null || e.lines().isEmpty()) {
            lines.putAll(open);
        } else {
            for (SupplierShipmentCreated.Line l : e.lines()) {
                BigDecimal q = BigDecimal.valueOf(l.quantity()).min(open.getOrDefault(l.itemId(), BigDecimal.ZERO));
                if (q.signum() > 0) {
                    lines.merge(l.itemId(), q, BigDecimal::add);
                }
            }
        }
        if (lines.isEmpty()) {
            // 已拦截（取消后供应商仍发货）或已全部发出：不推进库存与订单，交运营处理
            setIssue(d.deliveryNo, "SHIPPED_UNEXPECTED");
            dropship.count("ship", "UNEXPECTED", d);
            log.warn(
                    "ALERT supplier shipped nothing open on delivery, manual handling required: delivery={} po={}",
                    d.deliveryNo,
                    e.poNo());
            return;
        }
        PackageRow p = ship.recordExternalShipment(d, carrier, trackingNo, lines, e.occurredAt());
        dropship.count("ship", "SHIPPED", d);
        log.info("dropship package shipped: delivery={} po={} package={}", d.deliveryNo, e.poNo(), p.packageNo);
    }

    @ApplicationModuleListener
    void on(SupplierShipmentDelivered e) {
        if (!guard.firstTime(e.eventId(), "fulfillment.supplierDelivered")) {
            return;
        }
        safely(e.deliveryNo(), null, () -> {
            PackageRow p = outboundPackage(e.deliveryNo(), e.trackingNo());
            if (p == null || TrackStatus.DELIVERED.name().equals(p.trackStatus) || p.outboundAt == null) {
                return;
            }
            if (FulfillmentStore.instant(p.outboundAt).isAfter(s.now().minus(DELIVERED_FALLBACK))) {
                return; // 以承运商轨迹为准
            }
            tracking.apply(
                    FulfillmentStore.PROVIDER,
                    p.carrierCode,
                    p.trackingNo,
                    List.of(new TrackingService.Point(
                            e.deliveredAt() == null ? s.now() : e.deliveredAt(),
                            TrackStatus.DELIVERED.name(),
                            "SUPPLIER_REPORTED",
                            "Delivered (reported by supplier)",
                            null,
                            null,
                            false,
                            false)));
            log.info(
                    "dropship delivery confirmed by supplier report: delivery={} package={}",
                    e.deliveryNo(),
                    p.packageNo);
        });
    }

    @ApplicationModuleListener
    void on(PurchaseOrderFailed e) {
        if (!guard.firstTime(e.eventId(), "fulfillment.supplierFailed")) {
            return;
        }
        if ("OUT_OF_STOCK".equals(e.reasonCode())) {
            safely(
                    e.deliveryNo(),
                    null,
                    () -> delays.registerSupplierDelay(e.deliveryNo(), null, "SUPPLIER_OUT_OF_STOCK"));
        }
        markIssue(e.deliveryNo(), e.reasonCode() == null ? "PO_FAILED" : e.reasonCode());
        log.warn(
                "dropship purchase order failed, manual handling required: delivery={} po={} reason={}",
                e.deliveryNo(),
                e.poNo(),
                e.reasonCode());
    }

    @ApplicationModuleListener
    void on(PurchaseOrderDelayed e) {
        if (!guard.firstTime(e.eventId(), "fulfillment.supplierDelayed")) {
            return;
        }
        LocalDate newShipBy =
                e.newShipBy() == null ? null : LocalDate.ofInstant(e.newShipBy(), DelayPolicy.BUSINESS_ZONE);
        safely(e.deliveryNo(), null, () -> delays.registerSupplierDelay(e.deliveryNo(), newShipBy, "SUPPLIER_DELAY"));
    }

    // ---------------- 辅助 ----------------

    /** 在独立事务里处理；业务错误只记待办（issue 为空时只记日志），其他异常抛出让事件重投。 */
    private void safely(String deliveryNo, String issue, Runnable work) {
        try {
            requiresNew.executeWithoutResult(t -> work.run());
        } catch (BizException ex) {
            log.warn("supplier event handling rejected: delivery={} code={}", deliveryNo, ex.code());
            if (issue != null) {
                markIssue(deliveryNo, issue);
            }
        }
    }

    private void markIssue(String deliveryNo, String issue) {
        requiresNew.executeWithoutResult(t -> setIssue(deliveryNo, issue));
    }

    private void setIssue(String deliveryNo, String issue) {
        s.deliveries.update(
                null,
                new UpdateWrapper<DeliveryOrderRow>()
                        .set("supplier_issue", issue)
                        .set("updated_at", s.nowLdt())
                        .eq("delivery_no", deliveryNo)
                        .eq("ship_mode", SupplierShipMode.SUPPLIER));
    }

    private PackageRow outboundPackage(String deliveryNo, String trackingNo) {
        return s.packages.selectOne(new QueryWrapper<PackageRow>()
                .eq("biz_no", deliveryNo)
                .eq("direction", Direction.OUTBOUND.name())
                .eq("tracking_no", trackingNo.trim().toUpperCase(Locale.ROOT))
                .last("LIMIT 1"));
    }
}
