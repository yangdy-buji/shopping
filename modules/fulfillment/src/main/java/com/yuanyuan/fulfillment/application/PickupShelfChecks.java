package com.yuanyuan.fulfillment.application;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper;
import com.yuanyuan.fulfillment.api.DeliveryStatus;
import com.yuanyuan.fulfillment.infrastructure.DeliveryOrderRow;
import com.yuanyuan.fulfillment.infrastructure.PickupOrderMapper;
import com.yuanyuan.fulfillment.infrastructure.PickupOrderRow;
import com.yuanyuan.merchant.api.MerchantApi;
import java.util.List;
import org.springframework.stereotype.Component;

/**
 * 自助取件的包裹可能已被拿走而没扫码：退款前先由店员确认还在货架上（用户 2026-12-28 同意，变更 cn-#144，设计 24 页 §5.5）。
 * 到期（{@link PickupDesk}）与取消、未发货退款（{@link DeliveryIntercepts}）共用这里的判定。
 */
@Component
class PickupShelfChecks {

    private final FulfillmentStore s;
    private final PickupOrderMapper pickups;
    private final MerchantApi merchants;

    PickupShelfChecks(FulfillmentStore s, PickupOrderMapper pickups, MerchantApi merchants) {
        this.s = s;
        this.pickups = pickups;
        this.merchants = merchants;
    }

    /** 备好时或现在门店开着自助取件。 */
    boolean needed(PickupOrderRow po) {
        return Boolean.TRUE.equals(po.selfService)
                || merchants.getStores(List.of(po.storeId)).stream()
                        .anyMatch(st -> st.pickup().selfServiceEnabled());
    }

    /**
     * 拦截前调用（发货单已锁）：须先确认时记下售后单号并返回 true，拦截结果待定。店员自己发起的退款（到期已确认、无法备货）不用再确认。
     */
    boolean defer(String aftersaleNo, List<DeliveryOrderRow> deliveries) {
        for (DeliveryOrderRow d : deliveries) {
            if (!PickupDesk.SHIP_MODE.equals(d.shipMode)
                    || !DeliveryStatus.READY_FOR_PICKUP.name().equals(d.status)) {
                continue;
            }
            PickupOrderRow po = pickups.selectOne(new QueryWrapper<PickupOrderRow>()
                    .eq("delivery_no", d.deliveryNo)
                    .last("FOR UPDATE"));
            if (po == null || po.refundRequestedAt != null || !needed(po)) {
                continue;
            }
            pickups.update(
                    null,
                    new UpdateWrapper<PickupOrderRow>()
                            .set("cancel_aftersale_no", aftersaleNo)
                            .set("cancel_requested_at", s.nowLdt())
                            .set("updated_at", s.nowLdt())
                            .eq("delivery_no", d.deliveryNo));
            return true;
        }
        return false;
    }
}
