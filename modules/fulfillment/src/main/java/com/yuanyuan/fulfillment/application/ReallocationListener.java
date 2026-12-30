package com.yuanyuan.fulfillment.application;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper;
import com.yuanyuan.common.Money;
import com.yuanyuan.common.event.ConsumedEventGuard;
import com.yuanyuan.common.model.DeliveryBy;
import com.yuanyuan.common.site.SiteContext;
import com.yuanyuan.events.inventory.AllocationReallocated;
import com.yuanyuan.fulfillment.api.DeliveryStatus;
import com.yuanyuan.fulfillment.api.FulfillmentApi.FulfillmentLineDto;
import com.yuanyuan.fulfillment.api.PackageStatus;
import com.yuanyuan.fulfillment.infrastructure.DeliveryItemRow;
import com.yuanyuan.fulfillment.infrastructure.DeliveryOrderRow;
import com.yuanyuan.fulfillment.infrastructure.PackageRow;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.modulith.events.ApplicationModuleListener;
import org.springframework.stereotype.Component;

/**
 * 库存改派后更新发货单（订阅 AllocationReallocated；履约“改派”，库存“选仓（订单寻源）”改派；变更 iteration-4 #380）。
 *
 * <ul>
 *   <li>原仓发货单整张未出库、且未发数量恰好只有被改派的这一行这些件：<b>原地改仓</b>（warehouse_id、发货地址；已打的面单作废、回到待打单，
 *       seq 取目标仓同类发货单的下一个，避开唯一键 (order_no, warehouse_id, ship_mode, delivery_type, seq)）
 *   <li>其余情况（部分数量改派、原单还有其他行或已部分出库）：原单该行数量减去改派件数（实付按比例折出），作废原单未出库面单并按剩余整理；
 *       在目标仓并入同子单尚未打单的改派拆出单，没有则新建发货单（split_by_reallocation = 1，source_biz_no = 原发货单号，承诺时间与暂停沿用原单）
 *   <li>改派先于建履约单（付款前预占改派，或事件晚于 fulfill 送达）：建单时已按新分配拆仓，原仓发货单晚于事件创建即跳过
 *   <li>原单面单已挂交接批次（实物已交承运商）：不改动，记 ALERT 日志转人工——库存改派只应针对未出库数量
 * </ul>
 *
 * 运费差额由卖家承担，不向买家补收（库存 StockReallocator 注释）；改派不重新拆子单、不改金额。
 */
@Component
class ReallocationListener {

    private static final Logger log = LoggerFactory.getLogger(ReallocationListener.class);

    private final FulfillmentStore s;
    private final DeliveryControl control;
    private final VoidService voids;
    private final FulfillCreator creator;
    private final ShipmentProgress progress;
    private final ConsumedEventGuard guard;

    ReallocationListener(
            FulfillmentStore s,
            DeliveryControl control,
            VoidService voids,
            FulfillCreator creator,
            ShipmentProgress progress,
            ConsumedEventGuard guard) {
        this.s = s;
        this.control = control;
        this.voids = voids;
        this.creator = creator;
        this.progress = progress;
        this.guard = guard;
    }

    @ApplicationModuleListener
    void on(AllocationReallocated e) {
        if (!guard.firstTime(e.eventId(), "fulfillment.allocationReallocated")) {
            return;
        }
        apply(e);
    }

    /** 在调用方事务内处理一次改派；返回处理结果（测试与日志用）。 */
    Outcome apply(AllocationReallocated e) {
        if (e.fromWarehouseId() == e.toWarehouseId()
                || e.quantity() == null
                || e.quantity().signum() <= 0) {
            return Outcome.SKIPPED;
        }
        BigDecimal want = e.quantity();
        Outcome outcome = Outcome.SKIPPED;
        for (DeliveryOrderRow candidate : s.deliveriesOf(e.orderNo())) {
            if (want.signum() <= 0) {
                break;
            }
            if (!"NORMAL".equals(candidate.deliveryType)
                    || candidate.warehouseId == null
                    || candidate.warehouseId != e.fromWarehouseId()
                    || !FulfillmentStore.UNSHIPPED.contains(candidate.status)) {
                continue;
            }
            if (candidate.createdAt != null
                    && e.occurredAt() != null
                    && candidate.createdAt.isAfter(FulfillmentStore.ldt(e.occurredAt()))) {
                // 发货单在改派之后才建：建单时已按新分配拆仓
                continue;
            }
            DeliveryOrderRow d = s.deliveryForUpdate(candidate.deliveryNo);
            if (!FulfillmentStore.UNSHIPPED.contains(d.status)) {
                continue;
            }
            List<DeliveryItemRow> items = s.items(d.deliveryNo);
            DeliveryItemRow item = items.stream()
                    .filter(i -> i.itemId == e.itemId())
                    .findFirst()
                    .orElse(null);
            if (item == null) {
                continue;
            }
            BigDecimal take = FulfillmentStore.remaining(item).min(want);
            if (take.signum() <= 0) {
                continue;
            }
            List<PackageRow> packages = s.packagesOf(d.deliveryNo);
            if (packages.stream()
                    .anyMatch(p -> PackageStatus.LABELED.name().equals(p.status) && p.handoverBatchNo != null)) {
                log.warn(
                        "ALERT reallocation skipped, labels already handed over: order={} delivery={} item={}",
                        e.orderNo(),
                        d.deliveryNo,
                        e.itemId());
                outcome = Outcome.HANDED_OVER;
                continue;
            }
            boolean whole = items.stream().allMatch(i -> i.shippedQuantity.signum() == 0)
                    && items.stream()
                            .allMatch(i ->
                                    FulfillmentStore.remaining(i).compareTo(i == item ? take : BigDecimal.ZERO) == 0);
            if (whole) {
                moveWhole(d, packages, e.toWarehouseId());
                outcome = Outcome.MOVED;
            } else {
                split(d, item, take, e.toWarehouseId());
                outcome = Outcome.SPLIT;
            }
            want = want.subtract(take);
        }
        if (want.signum() > 0 && outcome != Outcome.SKIPPED) {
            log.warn(
                    "reallocation of order {} item {} left {} units without an unshipped delivery",
                    e.orderNo(),
                    e.itemId(),
                    want.toPlainString());
        }
        if (outcome == Outcome.MOVED || outcome == Outcome.SPLIT) {
            progress.recompute(e.orderNo());
        }
        return outcome;
    }

    enum Outcome {
        MOVED,
        SPLIT,
        HANDED_OVER,
        SKIPPED
    }

    /** 整张改仓：作废已打面单，回到待打单（商家配送仍为待商家发货），seq 取目标仓下一个。 */
    private void moveWhole(DeliveryOrderRow d, List<PackageRow> packages, long to) {
        boolean voided = false;
        for (PackageRow p : packages) {
            if (PackageStatus.LABELED.name().equals(p.status)) {
                voided |= voids.request(p);
            }
        }
        UpdateWrapper<DeliveryOrderRow> u = new UpdateWrapper<DeliveryOrderRow>()
                .set("warehouse_id", to)
                .set("ship_from_address_id", s.shipFromId(to))
                .set("seq", nextSeq(d, to))
                .set("updated_at", s.nowLdt())
                .setSql("version = version + 1")
                .eq("delivery_no", d.deliveryNo)
                .eq("version", d.version);
        if (DeliveryStatus.LABELED.name().equals(d.status) || voided) {
            u.set("status", DeliveryStatus.PENDING_LABEL.name())
                    .set("label_attempts", 0)
                    .set("label_fail_reason", null)
                    .set("label_fail_detail", null)
                    .set("auto_label_at", control.relabelAt(d));
        }
        if (s.deliveries.update(null, u) == 0) {
            throw new IllegalStateException("delivery changed concurrently: " + d.deliveryNo);
        }
        log.info("delivery {} moved, warehouseId {} -> {}", d.deliveryNo, d.warehouseId, to);
    }

    /** 部分改派：原单扣件数，目标仓并入或新建改派拆出单。 */
    private void split(DeliveryOrderRow d, DeliveryItemRow item, BigDecimal take, long to) {
        BigDecimal share = item.quantity.signum() == 0
                ? BigDecimal.ZERO
                : item.payAmount.multiply(take).divide(item.quantity, 2, RoundingMode.HALF_UP);
        s.deliveryItems.update(
                null,
                new UpdateWrapper<DeliveryItemRow>()
                        .setSql("quantity = quantity - {0}", take)
                        .setSql("pay_amount = pay_amount - {0}", share)
                        .eq("id", item.id));
        control.settleAfterCut(s.delivery(d.deliveryNo), DeliveryStatus.CANCELLED.name());

        DeliveryOrderRow target = s.deliveriesOf(d.orderNo).stream()
                .filter(x -> "NORMAL".equals(x.deliveryType)
                        && Boolean.TRUE.equals(x.splitByReallocation)
                        && x.warehouseId != null
                        && x.warehouseId == to
                        && (DeliveryStatus.PENDING_LABEL.name().equals(x.status)
                                || DeliveryStatus.PENDING_SELLER_SHIP.name().equals(x.status))
                        && s.packagesOf(x.deliveryNo).stream()
                                .noneMatch(p -> PackageStatus.LABELED.name().equals(p.status)
                                        || PackageStatus.OUTBOUND.name().equals(p.status)))
                .findFirst()
                .orElse(null);
        if (target == null) {
            target = newSplit(d, to);
            s.deliveries.insert(target);
        }
        DeliveryItemRow existing = s.deliveryItems.selectOne(new QueryWrapper<DeliveryItemRow>()
                .eq("delivery_no", target.deliveryNo)
                .eq("item_id", item.itemId));
        if (existing != null) {
            s.deliveryItems.update(
                    null,
                    new UpdateWrapper<DeliveryItemRow>()
                            .setSql("quantity = quantity + {0}", take)
                            .setSql("pay_amount = pay_amount + {0}", share)
                            .eq("id", existing.id));
        } else {
            creator.insertItem(
                    target.deliveryNo,
                    new FulfillmentLineDto(
                            item.itemId,
                            item.offerId,
                            item.productId,
                            item.itemType,
                            null,
                            item.title,
                            new com.yuanyuan.common.Quantity(take),
                            Money.of(share, SiteContext.currency()),
                            item.weightLb,
                            item.hazmatClass,
                            null),
                    take);
        }
        log.info(
                "delivery {} split {} units of item {} to delivery {}, warehouseId {}",
                d.deliveryNo,
                take.toPlainString(),
                item.itemId,
                target.deliveryNo,
                to);
    }

    private int nextSeq(DeliveryOrderRow d, long warehouseId) {
        return s.deliveriesOf(d.orderNo).stream()
                        .filter(x -> x.warehouseId != null
                                && x.warehouseId == warehouseId
                                && d.deliveryType.equals(x.deliveryType)
                                && d.shipMode.equals(x.shipMode))
                        .mapToInt(x -> x.seq)
                        .max()
                        .orElse(0)
                + 1;
    }

    /** 改派拆出单：沿用原单的履约单、收件人、承诺时间、备注与暂停；平台配送立即进入自动打单（冷静期已过）。 */
    private DeliveryOrderRow newSplit(DeliveryOrderRow base, long to) {
        DeliveryOrderRow d = new DeliveryOrderRow();
        d.id = s.ids.nextId();
        d.deliveryNo = s.nextDeliveryNo();
        d.fulfillmentNo = base.fulfillmentNo;
        d.orderNo = base.orderNo;
        d.parentOrderNo = base.parentOrderNo;
        d.bizCode = base.bizCode;
        d.sellerId = base.sellerId;
        d.buyerId = base.buyerId;
        d.warehouseId = to;
        d.shipFromAddressId = s.shipFromId(to);
        d.shipMode = base.shipMode;
        d.deliveryBy = base.deliveryBy;
        d.deliveryType = "NORMAL";
        d.seq = nextSeq(base, to);
        d.sourceBizNo = base.deliveryNo;
        d.splitByReallocation = true;
        d.aftersaleHold = base.aftersaleHold;
        d.disputeHold = base.disputeHold;
        d.riskHold = base.riskHold;
        d.status = base.deliveryBy == DeliveryBy.SELLER
                ? DeliveryStatus.PENDING_SELLER_SHIP.name()
                : DeliveryStatus.PENDING_LABEL.name();
        d.receiverSnapshot = base.receiverSnapshot;
        d.receiverZip = base.receiverZip;
        d.receiverState = base.receiverState;
        d.receiverProvince = base.receiverProvince;
        d.receiverDistrict = base.receiverDistrict;
        d.receiverRegionCode = base.receiverRegionCode;
        d.receiverCity = base.receiverCity;
        d.addressVersion = base.addressVersion;
        d.addressChanged = base.addressChanged;
        d.autoLabelAt = base.deliveryBy == DeliveryBy.SELLER ? null : control.relabelAt(base);
        d.labelAttempts = 0;
        d.shipRemark = base.shipRemark;
        d.workInstructions = base.workInstructions;
        d.promisedShipBy = base.promisedShipBy;
        d.currentShipBy = base.currentShipBy;
        d.promisedDeliveryLatest = base.promisedDeliveryLatest;
        d.delayNoticeStatus = base.delayNoticeStatus;
        d.delaySeq = base.delaySeq;
        d.delayConsent = base.delayConsent;
        d.consentDeadlineAt = base.consentDeadlineAt;
        d.registeredNewShipBy = base.registeredNewShipBy;
        d.shipReminded = base.shipReminded;
        d.overdueFlag = base.overdueFlag;
        d.pickupCheckStatus = com.yuanyuan.fulfillment.domain.PickupCheckStatus.NONE.name();
        d.version = 0;
        d.createdAt = s.nowLdt();
        d.updatedAt = d.createdAt;
        return d;
    }
}
