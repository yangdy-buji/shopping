package com.yuanyuan.fulfillment.application;

import com.yuanyuan.fulfillment.api.BuyerFulfillmentApi;
import java.util.List;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** BuyerFulfillmentApi 实现：物流轨迹（逐包裹）与 FTC 延迟通知回复；只返回本人子单的数据。 */
@Service
class BuyerFulfillmentService implements BuyerFulfillmentApi {

    private final DeliveryQueries queries;
    private final DelayService delays;

    BuyerFulfillmentService(DeliveryQueries queries, DelayService delays) {
        this.queries = queries;
        this.delays = delays;
    }

    @Override
    @Transactional(readOnly = true)
    public List<PackageTrackingView> getTracking(long buyerId, String orderNo) {
        return queries.tracking(buyerId, orderNo);
    }

    @Override
    @Transactional(readOnly = true)
    public List<DelayNoticeView> listDelayNotices(long buyerId, String orderNo) {
        return delays.list(orderNo, buyerId);
    }

    @Override
    public DelayNoticeView respondDelayNotice(RespondDelayCommand cmd) {
        return delays.respond(cmd);
    }
}
