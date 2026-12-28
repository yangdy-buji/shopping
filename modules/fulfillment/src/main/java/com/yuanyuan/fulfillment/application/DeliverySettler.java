package com.yuanyuan.fulfillment.application;

import com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper;
import com.yuanyuan.common.model.DeliveryBy;
import com.yuanyuan.fulfillment.api.DeliveryStatus;
import com.yuanyuan.fulfillment.api.PackageStatus;
import com.yuanyuan.fulfillment.infrastructure.DeliveryItemRow;
import com.yuanyuan.fulfillment.infrastructure.DeliveryOrderRow;
import com.yuanyuan.fulfillment.infrastructure.PackageRow;
import com.yuanyuan.fulfillment.infrastructure.PickupOrderMapper;
import com.yuanyuan.fulfillment.infrastructure.PickupOrderRow;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import org.springframework.stereotype.Component;

/** 拦截扣减后整理发货单、重打时间（从 {@link DeliveryControl} 拆出，iteration-5 #886）。 */
@Component
class DeliverySettler {

    private final FulfillmentStore s;
    private final VoidService voids;
    private final PickupOrderMapper pickups;

    DeliverySettler(FulfillmentStore s, VoidService voids, PickupOrderMapper pickups) {
        this.s = s;
        this.voids = voids;
        this.pickups = pickups;
    }

    /** 扣减后整理发货单：作废未出库面单，按剩余数量决定 INTERCEPTED / CANCELLED / SHIPPED / 回到待打单。返回作废的包裹号。 */
    List<String> settleAfterCut(DeliveryOrderRow d, String terminal) {
        List<String> voided = new ArrayList<>();
        for (PackageRow p : s.packagesOf(d.deliveryNo)) {
            if (PackageStatus.LABELED.name().equals(p.status) && voids.request(p)) {
                voided.add(p.packageNo);
            }
        }
        List<DeliveryItemRow> items = s.items(d.deliveryNo);
        boolean nothingLeft =
                items.stream().allMatch(i -> FulfillmentStore.remaining(i).signum() <= 0);
        boolean anyShipped = items.stream().anyMatch(i -> i.shippedQuantity.signum() > 0);
        UpdateWrapper<DeliveryOrderRow> u = new UpdateWrapper<DeliveryOrderRow>()
                .set("updated_at", s.nowLdt())
                .setSql("version = version + 1")
                .eq("delivery_no", d.deliveryNo);
        if (nothingLeft && anyShipped) {
            Instant lastOut = s.packagesOf(d.deliveryNo).stream()
                    .map(p -> FulfillmentStore.instant(p.outboundAt))
                    .filter(Objects::nonNull)
                    .max(Comparator.naturalOrder())
                    .orElse(s.now());
            u.set("status", DeliveryStatus.SHIPPED.name())
                    .set("shipped_at", FulfillmentStore.ldt(lastOut))
                    .set("auto_label_at", null);
        } else if (nothingLeft) {
            u.set("status", terminal).set("intercepted_at", s.nowLdt()).set("auto_label_at", null);
            if (PickupDesk.SHIP_MODE.equals(d.shipMode)) {
                // 自提单取消：腾出取货号
                pickups.update(
                        null,
                        new UpdateWrapper<PickupOrderRow>()
                                .set("active_seq", null)
                                .set("updated_at", s.nowLdt())
                                .eq("delivery_no", d.deliveryNo));
            }
        } else if (!voided.isEmpty() && DeliveryStatus.LABELED.name().equals(d.status)) {
            u.set("status", DeliveryStatus.PENDING_LABEL.name())
                    .set("label_attempts", 0)
                    .set("auto_label_at", relabelAt(d));
        } else {
            return voided;
        }
        s.deliveries.update(null, u);
        return voided;
    }

    java.time.LocalDateTime relabelAt(DeliveryOrderRow d) {
        if (SupplierShipMode.isSupplier(d)) {
            return s.nowLdt(); // 直发：交接时间（不打面单，不受自动打单开关影响）
        }
        return d.deliveryBy == DeliveryBy.PLATFORM && Boolean.TRUE.equals(s.setting(d.sellerId).autoLabelEnabled)
                ? s.nowLdt()
                : null;
    }
}
