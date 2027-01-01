package com.yuanyuan.fulfillment.api;

import com.yuanyuan.fulfillment.api.InstantDeskApi.RiderView;
import java.time.Instant;

/** 买家侧的同城即时配送（变更 cn-#170，设计 24 页 §6.3）：订单页的备货与骑手进度。 */
public interface BuyerInstantApi {

    /** 子单的配送进度；发货单还没建好（刚付款）返回备货中。调用方先确认订单属于该买家且是即时配送。 */
    InstantInfo info(long buyerId, String orderNo);

    /** 骑手姓名、电话与位置，向配送公司现查；只在骑手已接单、还没送到时给，其余为 null。不落库，调用方不得写日志。 */
    RiderView rider(long buyerId, String orderNo);

    enum Stage {
        /** 门店备货中。 */
        PREPARING,
        /** 已备好，正在找骑手。 */
        FINDING_RIDER,
        /** 骑手已接单，正去门店。 */
        RIDER_ASSIGNED,
        /** 骑手已到店取货。 */
        RIDER_AT_STORE,
        DELIVERING,
        /** 骑手没送到：门店会联系买家。 */
        DELIVERY_FAILED,
        DELIVERED,
        CANCELED
    }

    /**
     * @param delayed 一直没叫到骑手，门店在处理；只在 FINDING_RIDER 时可能为 true
     * @param canceling 已申请取消，正在撤回骑手
     */
    record InstantInfo(
            Stage stage,
            boolean delayed,
            boolean canceling,
            String storeName,
            Integer distanceMeters,
            Instant expectedReadyAt,
            Instant readyAt) {}
}
