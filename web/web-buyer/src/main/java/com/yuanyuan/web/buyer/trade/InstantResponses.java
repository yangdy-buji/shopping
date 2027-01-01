package com.yuanyuan.web.buyer.trade;

import com.yuanyuan.fulfillment.api.BuyerInstantApi;
import com.yuanyuan.fulfillment.api.InstantDeskApi.RiderView;
import java.time.Instant;

/** 同城即时配送的买家响应（变更 cn-#170）。 */
final class InstantResponses {

    private InstantResponses() {}

    /**
     * @param stage PREPARING（备货中）/ FINDING_RIDER（已备好，找骑手）/ RIDER_ASSIGNED（骑手去门店）/ RIDER_AT_STORE（骑手已到店）/
     *     DELIVERING（配送中）/ DELIVERY_FAILED（没送到，门店会联系）/ DELIVERED / CANCELED
     * @param delayed 一直没叫到骑手，门店在处理；这时可以取消订单全额退款
     * @param canceling 已申请取消，撤回骑手后退款
     * @param storeName 发货门店；刚付款还没建好发货单时为 null，下面三项同
     * @param distanceMeters 门店到收货地址的直线距离（米）
     * @param expectedReadyAt 预计备好时间
     */
    record InstantInfoResponse(
            String stage,
            boolean delayed,
            boolean canceling,
            String storeName,
            Integer distanceMeters,
            Instant expectedReadyAt,
            Instant readyAt) {
        static InstantInfoResponse of(BuyerInstantApi.InstantInfo i) {
            return new InstantInfoResponse(
                    i.stage().name(),
                    i.delayed(),
                    i.canceling(),
                    i.storeName(),
                    i.distanceMeters(),
                    i.expectedReadyAt(),
                    i.readyAt());
        }
    }

    /**
     * @param found false 表示现在没有骑手，或配送公司还没给出信息，其余为 null
     * @param longitude 骑手位置（gcj02）；没有为 null，与 latitude 一起
     */
    record InstantRiderResponse(boolean found, String name, String phone, String longitude, String latitude) {
        static InstantRiderResponse of(RiderView r) {
            if (r == null) {
                return new InstantRiderResponse(false, null, null, null, null);
            }
            boolean located = r.longitude() != null && r.latitude() != null;
            return new InstantRiderResponse(
                    true,
                    r.name(),
                    r.phone(),
                    located ? r.longitude().toPlainString() : null,
                    located ? r.latitude().toPlainString() : null);
        }

        @Override
        public String toString() {
            return "InstantRiderResponse[found=" + found + "]";
        }
    }
}
