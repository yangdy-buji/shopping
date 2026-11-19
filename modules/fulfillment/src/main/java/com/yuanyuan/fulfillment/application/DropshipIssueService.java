package com.yuanyuan.fulfillment.application;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper;
import com.yuanyuan.common.BizException;
import com.yuanyuan.common.config.FeatureFlags;
import com.yuanyuan.fulfillment.api.Direction;
import com.yuanyuan.fulfillment.api.DropshipIssueApi;
import com.yuanyuan.fulfillment.api.FulfillmentError;
import com.yuanyuan.fulfillment.api.PackageStatus;
import com.yuanyuan.fulfillment.api.TrackStatus;
import com.yuanyuan.fulfillment.infrastructure.DeliveryOrderRow;
import com.yuanyuan.fulfillment.infrastructure.PackageRow;
import com.yuanyuan.supply.api.PurchaseOrderApi.PurchaseOrderView;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 直发发货单待办（平台 SPI 计划 S8，platform-spi #397、#398）：
 *
 * <ul>
 *   <li>{@link DropshipIssueApi}：后台列出 {@code supplier_issue} 不为空的直发发货单；重新交接（HANDOFF_FAILED 且无采购单）、标记已处理。
 *   <li>签收兜底扫描 {@link #checkDeliveries}（任务 {@code fulfillment.dropship-delivery-check}）：直发包裹出库后过了承诺送达上限（没有承诺按出库 + 7 天）
 *       再加 {@code fulfillment.dropship.delivery-confirm-days}（默认 3）天仍没有签收轨迹时，查当前采购单：供应商已报告签收（DELIVERED）就按供应商报告
 *       写一条签收轨迹（与事件兜底同一路径 {@code TrackingService.apply}，原因码 SUPPLIER_REPORTED）；否则置待办 DELIVERY_UNCONFIRMED 交运营核实
 *       （亚马逊对卖家自配送订单也是「过了最晚送达日仍无签收 → 卖家核实或按丢件处理」）。丢件判定 {@code fulfillment.package-lost}（轨迹停更 5 天）照常，
 *       已判丢件的包裹不再是出库状态，不在本扫描内。开关同交接 {@code supply.handoff}。
 * </ul>
 */
@Component
public class DropshipIssueService implements DropshipIssueApi {

    private static final Logger log = LoggerFactory.getLogger(DropshipIssueService.class);
    static final String FLAG = SupplierHandoffService.FLAG;

    private final FulfillmentStore s;
    private final DropshipSupply supply;
    private final TrackingService tracking;
    private final FeatureFlags flags;
    private final TransactionTemplate tx;

    DropshipIssueService(
            FulfillmentStore s,
            DropshipSupply supply,
            TrackingService tracking,
            FeatureFlags flags,
            PlatformTransactionManager txm) {
        this.s = s;
        this.supply = supply;
        this.tracking = tracking;
        this.flags = flags;
        this.tx = new TransactionTemplate(txm);
    }

    @Override
    public List<DropshipIssueView> list(String issue, int limit) {
        QueryWrapper<DeliveryOrderRow> q = new QueryWrapper<DeliveryOrderRow>()
                .eq("ship_mode", SupplierShipMode.SUPPLIER)
                .isNotNull("supplier_issue");
        if (issue != null && !issue.isBlank()) {
            q.eq("supplier_issue", issue.trim());
        }
        q.orderByDesc("updated_at").last("LIMIT " + Math.max(1, Math.min(limit, 500)));
        return s.deliveries.selectList(q).stream()
                .map(DropshipIssueService::view)
                .toList();
    }

    @Override
    public DropshipIssueView retryHandoff(String deliveryNo) {
        return tx.execute(t -> {
            DeliveryOrderRow d = s.deliveryForUpdate(deliveryNo);
            if (!SupplierShipMode.isSupplier(d) || !HANDOFF_FAILED.equals(d.supplierIssue) || d.supplierPoNo != null) {
                throw new BizException(FulfillmentError.FUL_DROPSHIP_ISSUE_STATE);
            }
            s.deliveries.update(
                    null,
                    new UpdateWrapper<DeliveryOrderRow>()
                            .set("handoff_attempts", 0)
                            .set("auto_label_at", s.nowLdt())
                            .set("supplier_issue", null)
                            .set("updated_at", s.nowLdt())
                            .setSql("version = version + 1")
                            .eq("delivery_no", deliveryNo));
            return view(s.delivery(deliveryNo));
        });
    }

    @Override
    public DropshipIssueView resolve(String deliveryNo) {
        return tx.execute(t -> {
            DeliveryOrderRow d = s.deliveryForUpdate(deliveryNo);
            if (!SupplierShipMode.isSupplier(d) || d.supplierIssue == null) {
                throw new BizException(FulfillmentError.FUL_DROPSHIP_ISSUE_STATE);
            }
            s.deliveries.update(
                    null,
                    new UpdateWrapper<DeliveryOrderRow>()
                            .set("supplier_issue", null)
                            .set("updated_at", s.nowLdt())
                            .setSql("version = version + 1")
                            .eq("delivery_no", deliveryNo));
            return view(s.delivery(deliveryNo));
        });
    }

    /** 签收兜底扫描；返回按供应商报告推进签收的包裹数。 */
    public int checkDeliveries(int limit) {
        if (!flags.isOn(FLAG)) {
            return 0;
        }
        int graceDays = s.config.getInt("fulfillment.dropship.delivery-confirm-days", 3);
        Instant now = s.now();
        AtomicInteger confirmed = new AtomicInteger();
        long cursor = 0;
        while (true) {
            List<PackageRow> page = s.packages.selectList(new QueryWrapper<PackageRow>()
                    .eq("status", PackageStatus.OUTBOUND.name())
                    .eq("direction", Direction.OUTBOUND.name())
                    .notIn("track_status", FulfillmentStore.names(TrackStatus.DELIVERED, TrackStatus.RETURN_TO_SENDER))
                    .lt("outbound_at", s.ldt(now.minus(Duration.ofDays(graceDays))))
                    .gt("id", cursor)
                    .orderByAsc("id")
                    .last("LIMIT %d".formatted(limit)));
            if (page.isEmpty()) {
                return confirmed.get();
            }
            Map<String, DeliveryOrderRow> deliveries =
                    s.deliveriesByNo(page.stream().map(p -> p.bizNo).distinct().toList());
            List<PackageRow> due = page.stream()
                    .filter(p -> deliveryConfirmDue(p, deliveries.get(p.bizNo), now, graceDays))
                    .toList();
            FulfillmentStore.eachIsolated(FulfillmentJobs.DROPSHIP_DELIVERY_CHECK, due, p -> p.packageNo, p -> {
                if (confirm(p, deliveries.get(p.bizNo))) {
                    confirmed.incrementAndGet();
                }
            });
            if (page.size() < limit) {
                return confirmed.get();
            }
            cursor = page.getLast().id;
        }
    }

    /** 直发发货单的包裹：承诺送达上限（没有按出库 + 7 天）+ graceDays 已过。 */
    static boolean deliveryConfirmDue(PackageRow p, DeliveryOrderRow d, Instant now, int graceDays) {
        if (d == null || !SupplierShipMode.isSupplier(d) || p.outboundAt == null) {
            return false;
        }
        Instant base = d.promisedDeliveryLatest != null
                ? FulfillmentStore.instant(d.promisedDeliveryLatest)
                : FulfillmentStore.instant(p.outboundAt).plus(Duration.ofDays(7));
        return !now.isBefore(base.plus(Duration.ofDays(graceDays)));
    }

    private boolean confirm(PackageRow p, DeliveryOrderRow d) {
        Optional<PurchaseOrderView> po = supply.current(d);
        if (po.isPresent() && "DELIVERED".equals(po.get().status())) {
            tracking.apply(
                    FulfillmentStore.PROVIDER,
                    p.carrierCode,
                    p.trackingNo,
                    List.of(new TrackingService.Point(
                            s.now(),
                            TrackStatus.DELIVERED.name(),
                            "SUPPLIER_REPORTED",
                            "Delivered (reported by supplier)",
                            null,
                            null,
                            false,
                            false)));
            log.info(
                    "dropship delivery confirmed by supplier status: delivery={} package={}",
                    d.deliveryNo,
                    p.packageNo);
            return true;
        }
        if (d.supplierIssue == null) {
            s.deliveries.update(
                    null,
                    new UpdateWrapper<DeliveryOrderRow>()
                            .set("supplier_issue", DELIVERY_UNCONFIRMED)
                            .set("updated_at", s.nowLdt())
                            .eq("delivery_no", d.deliveryNo)
                            .isNull("supplier_issue"));
            log.warn(
                    "ALERT dropship package past delivery promise without delivery: delivery={} package={}",
                    d.deliveryNo,
                    p.packageNo);
        }
        return false;
    }

    private static DropshipIssueView view(DeliveryOrderRow d) {
        return new DropshipIssueView(
                d.deliveryNo,
                d.orderNo,
                d.status,
                d.supplierPoNo,
                d.supplierIssue,
                d.handoffAttempts == null ? 0 : d.handoffAttempts,
                d.currentShipBy == null ? null : FulfillmentStore.instant(d.currentShipBy),
                d.shippedAt == null ? null : FulfillmentStore.instant(d.shippedAt),
                d.updatedAt == null ? null : FulfillmentStore.instant(d.updatedAt));
    }
}
