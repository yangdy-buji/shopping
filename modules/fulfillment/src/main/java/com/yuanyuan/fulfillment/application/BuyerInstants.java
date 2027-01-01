package com.yuanyuan.fulfillment.application;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.yuanyuan.fulfillment.api.BuyerInstantApi;
import com.yuanyuan.fulfillment.api.DeliveryStatus;
import com.yuanyuan.fulfillment.api.InstantDeskApi;
import com.yuanyuan.fulfillment.api.InstantDeskApi.Attention;
import com.yuanyuan.fulfillment.api.InstantDeskApi.RiderView;
import com.yuanyuan.fulfillment.api.RiderStatus;
import com.yuanyuan.fulfillment.infrastructure.DeliveryOrderRow;
import com.yuanyuan.fulfillment.infrastructure.InstantOrderRow;
import java.util.Set;
import org.springframework.stereotype.Service;

/** 见 {@link BuyerInstantApi}（变更 cn-#170）。 */
@Service
class BuyerInstants implements BuyerInstantApi {

    private static final Set<Stage> WITH_RIDER = Set.of(Stage.RIDER_ASSIGNED, Stage.RIDER_AT_STORE, Stage.DELIVERING);

    private final FulfillmentStore s;
    private final InstantDispatchStore store;
    private final InstantDeskApi desk;

    BuyerInstants(FulfillmentStore s, InstantDispatchStore store, InstantDeskApi desk) {
        this.s = s;
        this.store = store;
        this.desk = desk;
    }

    @Override
    public InstantInfo info(long buyerId, String orderNo) {
        InstantOrderRow io = ofOrder(buyerId, orderNo);
        if (io == null) {
            return new InstantInfo(Stage.PREPARING, false, false, null, null, null, null);
        }
        Stage stage = stage(io);
        return new InstantInfo(
                stage,
                stage == Stage.FINDING_RIDER && io.attention != null,
                io.cancelAftersaleNo != null && (stage != Stage.CANCELED && stage != Stage.DELIVERED),
                io.storeName,
                io.distanceMeters,
                FulfillmentStore.instant(io.expectedReadyAt),
                FulfillmentStore.instant(io.readyAt));
    }

    @Override
    public RiderView rider(long buyerId, String orderNo) {
        InstantOrderRow io = ofOrder(buyerId, orderNo);
        return io == null || !WITH_RIDER.contains(stage(io)) ? null : desk.rider(io.sellerId, io.deliveryNo);
    }

    private Stage stage(InstantOrderRow io) {
        DeliveryOrderRow d = s.delivery(io.deliveryNo);
        return stage(
                DeliveryStatus.valueOf(d.status),
                io.riderStatus == null ? null : RiderStatus.valueOf(io.riderStatus),
                io.attention);
    }

    static Stage stage(DeliveryStatus status, RiderStatus rider, String attention) {
        return switch (status) {
            case READY_FOR_RIDER ->
                rider == RiderStatus.ACCEPTED
                        ? Stage.RIDER_ASSIGNED
                        : rider == RiderStatus.ARRIVED ? Stage.RIDER_AT_STORE : Stage.FINDING_RIDER;
            case SHIPPED, PARTIALLY_SHIPPED ->
                Attention.RETURNED.name().equals(attention)
                                || Attention.FAILED_ON_WAY.name().equals(attention)
                        ? Stage.DELIVERY_FAILED
                        : Stage.DELIVERING;
            case DELIVERED -> Stage.DELIVERED;
            case INTERCEPTED, CANCELLED -> Stage.CANCELED;
            default -> Stage.PREPARING;
        };
    }

    private InstantOrderRow ofOrder(long buyerId, String orderNo) {
        return store.orders.selectOne(new QueryWrapper<InstantOrderRow>()
                .eq("order_no", orderNo)
                .eq("buyer_id", buyerId)
                .orderByDesc("id")
                .last("LIMIT 1"));
    }
}
