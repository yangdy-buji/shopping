package com.yuanyuan.fulfillment.application;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.yuanyuan.common.BizException;
import com.yuanyuan.common.CommonError;
import com.yuanyuan.common.i18n.MessageText;
import com.yuanyuan.common.model.DeliveryBy;
import com.yuanyuan.common.site.SiteContext;
import com.yuanyuan.fulfillment.api.DelayConsent;
import com.yuanyuan.fulfillment.api.DeliveryStatus;
import com.yuanyuan.fulfillment.api.FulfillmentApi.FulfillmentLineDto;
import com.yuanyuan.fulfillment.api.FulfillmentApi.PostalAddressDto;
import com.yuanyuan.fulfillment.api.FulfillmentApi.ReshipAllocation;
import com.yuanyuan.fulfillment.api.FulfillmentApi.ReshipCommand;
import com.yuanyuan.fulfillment.api.FulfillmentApi.ReshipView;
import com.yuanyuan.fulfillment.api.FulfillmentError;
import com.yuanyuan.fulfillment.domain.DelayNoticeStatus;
import com.yuanyuan.fulfillment.domain.PickupCheckStatus;
import com.yuanyuan.fulfillment.infrastructure.DeliveryItemRow;
import com.yuanyuan.fulfillment.infrastructure.DeliveryOrderRow;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Component;

/** 补发发货单（从 {@link DeliveryControl} 拆出，iteration-5 #886；事务在 DeliveryControl 的入口方法上）。 */
@Component
class DeliveryReships {

    private final FulfillmentStore s;
    private final FulfillCreator creator;
    private final DeliverySettler settler;

    DeliveryReships(FulfillmentStore s, FulfillCreator creator, DeliverySettler settler) {
        this.s = s;
        this.creator = creator;
        this.settler = settler;
    }

    /** 补发（库存已由售后按 RESHIP_DEDUCT 扣减）：按分配每仓一张 RESHIP 发货单（seq 递增），不经冷静期立即进入自动打单。幂等键 aftersaleNo。 */
    ReshipView reship(ReshipCommand cmd) {
        if (cmd == null
                || cmd.aftersaleNo() == null
                || cmd.allocations() == null
                || cmd.allocations().isEmpty()) {
            throw new BizException(CommonError.COMMON_INVALID_ARGUMENT);
        }
        List<DeliveryOrderRow> existing = s.deliveries.selectList(new QueryWrapper<DeliveryOrderRow>()
                .eq("source_biz_no", cmd.aftersaleNo())
                .eq("delivery_type", "RESHIP"));
        if (!existing.isEmpty()) {
            return new ReshipView(
                    cmd.aftersaleNo(), existing.stream().map(d -> d.deliveryNo).toList());
        }
        List<DeliveryOrderRow> originals = s.deliveriesOf(cmd.orderNo()).stream()
                .filter(d -> "NORMAL".equals(d.deliveryType))
                .toList();
        if (originals.isEmpty()) {
            throw new BizException(FulfillmentError.FUL_DELIVERY_NOT_FOUND);
        }
        DeliveryOrderRow base = originals.getFirst();
        Map<Long, DeliveryItemRow> originalItems = new LinkedHashMap<>();
        originals.forEach(d -> s.items(d.deliveryNo).forEach(i -> originalItems.putIfAbsent(i.itemId, i)));
        Map<Long, List<ReshipAllocation>> byWarehouse = new LinkedHashMap<>();
        cmd.allocations()
                .forEach(a -> byWarehouse
                        .computeIfAbsent(a.warehouseId(), k -> new ArrayList<>())
                        .add(a));
        FulfillmentStore.Receiver receiver = s.decrypt(base.receiverSnapshot);
        PostalAddressDto shipTo = cmd.shipTo() == null ? receiver.address() : cmd.shipTo();
        Instant now = s.now();
        List<String> nos = new ArrayList<>();
        for (Map.Entry<Long, List<ReshipAllocation>> e : byWarehouse.entrySet()) {
            int seq = s.deliveriesOf(cmd.orderNo()).stream()
                            .filter(d -> "RESHIP".equals(d.deliveryType) && d.warehouseId.equals(e.getKey()))
                            .mapToInt(d -> d.seq)
                            .max()
                            .orElse(0)
                    + 1;
            DeliveryOrderRow d = newReshipDelivery(
                    base, e.getKey(), seq, cmd.aftersaleNo(), shipTo, receiver.email(), cmd.shipTo() != null, now);
            s.deliveries.insert(d);
            for (ReshipAllocation a : e.getValue()) {
                insertReshipItem(d.deliveryNo, originalItems.get(a.itemId()), a);
            }
            nos.add(d.deliveryNo);
        }
        return new ReshipView(cmd.aftersaleNo(), nos);
    }

    /** 补发发货单：沿用原单的履约单、配送方与备注；不经冷静期立即进入自动打单，承诺 3 天内发出。 */
    private DeliveryOrderRow newReshipDelivery(
            DeliveryOrderRow base,
            long warehouseId,
            int seq,
            String aftersaleNo,
            PostalAddressDto shipTo,
            String email,
            boolean addressChanged,
            Instant now) {
        DeliveryOrderRow d = new DeliveryOrderRow();
        d.id = s.ids.nextId();
        d.deliveryNo = s.nextDeliveryNo();
        d.fulfillmentNo = base.fulfillmentNo;
        d.orderNo = base.orderNo;
        d.parentOrderNo = base.parentOrderNo;
        d.bizCode = base.bizCode;
        d.sellerId = base.sellerId;
        d.buyerId = base.buyerId;
        d.warehouseId = warehouseId;
        d.shipFromAddressId = s.shipFromId(warehouseId);
        // 直发单在原虚拟仓补发：仍由供应商发货（交接任务为补发发货单另建采购单，平台 SPI S6）
        boolean supplier = SupplierShipMode.isSupplier(base) && base.warehouseId == warehouseId;
        d.shipMode = supplier ? SupplierShipMode.SUPPLIER : "CARRIER";
        d.deliveryBy = base.deliveryBy;
        d.deliveryType = "RESHIP";
        d.seq = seq;
        d.sourceBizNo = aftersaleNo;
        d.splitByReallocation = false;
        d.status = base.deliveryBy == DeliveryBy.SELLER
                ? DeliveryStatus.PENDING_SELLER_SHIP.name()
                : DeliveryStatus.PENDING_LABEL.name();
        d.receiverSnapshot = s.encrypt(shipTo, email);
        FulfillmentStore.ReceiverColumns.of(shipTo).applyTo(d);
        d.addressVersion = base.addressVersion;
        d.addressChanged = addressChanged;
        d.riskHold = false;
        d.autoLabelAt = base.deliveryBy == DeliveryBy.SELLER ? null : settler.relabelAt(base);
        d.labelAttempts = 0;
        d.shipRemark = base.shipRemark;
        d.workInstructions = supplier ? null : base.workInstructions;
        d.promisedShipBy = FulfillmentStore.ldt(now.plus(Duration.ofDays(3)));
        d.currentShipBy = d.promisedShipBy;
        d.delayNoticeStatus = DelayNoticeStatus.NONE.name();
        d.delaySeq = 0;
        d.delayConsent = DelayConsent.NONE.name();
        d.shipReminded = false;
        d.overdueFlag = false;
        d.pickupCheckStatus = PickupCheckStatus.NONE.name();
        d.version = 0;
        d.createdAt = FulfillmentStore.ldt(now);
        d.updatedAt = d.createdAt;
        return d;
    }

    /** 补发明细：取原发货单行的商品快照，实付按补发数量比例折算（只用于保价与签名阈值，不涉及退款）。 */
    private void insertReshipItem(String deliveryNo, DeliveryItemRow o, ReshipAllocation a) {
        if (o == null) {
            throw new BizException(
                    CommonError.COMMON_INVALID_ARGUMENT,
                    MessageText.variant(CommonError.COMMON_INVALID_ARGUMENT, "fulfillment.unknownItem", a.itemId()));
        }
        creator.insertItem(
                deliveryNo,
                new FulfillmentLineDto(
                        o.itemId,
                        o.offerId,
                        o.productId,
                        o.itemType,
                        null,
                        o.title,
                        a.quantity(),
                        com.yuanyuan.common.Money.of(
                                o.payAmount
                                        .multiply(a.quantity().value())
                                        .divide(o.quantity, 2, java.math.RoundingMode.HALF_UP),
                                SiteContext.currency()),
                        o.weightLb,
                        o.hazmatClass,
                        null),
                a.quantity().value());
    }
}
