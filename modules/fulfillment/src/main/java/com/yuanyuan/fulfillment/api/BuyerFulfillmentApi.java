package com.yuanyuan.fulfillment.api;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;

/**
 * 买家端履约（履约“服务接口（Java）”BuyerFulfillmentApi；调用方 web-buyer，buyerId 由接口层从登录态填入）。
 * 发货单不属于该买家时返回空列表（物流）或 FUL_DELIVERY_NOT_FOUND（延迟回复）。
 *
 * <p>迭代 3：物流轨迹与 FTC 延迟通知回复（respondDelayNotice 见履约“发货时效承诺与延迟”）。服务券、凭证方法（myVouchers、voucherDetail、
 * issueRedeemToken、viewCredential）随虚拟商品加入（变更 iteration-3 #35）。
 */
public interface BuyerFulfillmentApi {

    /** 子单的正向包裹与轨迹（按出库时间）；show_tracking_before_pickup 关闭时揽收前不返回运单号。 */
    List<PackageTrackingView> getTracking(long buyerId, String orderNo);

    /** 子单的延迟通知（含已回复），供订单详情展示“同意等待 / 取消”入口。 */
    List<DelayNoticeView> listDelayNotices(long buyerId, String orderNo);

    /**
     * 回复延迟通知：CONSENT 记 EXPRESS 同意并以 newShipBy 为新期限；CANCEL 记 DECLINED 并发 ShipmentCancelRequired（售后建系统未发货仅退款）。
     * 只能回复最新一次且未过 consent_deadline_at 的通知，否则 FUL_DELAY_RESPONSE_CLOSED。幂等键 deliveryNo + seq（同一回复重复调用返回原结果）。
     */
    DelayNoticeView respondDelayNotice(RespondDelayCommand cmd);

    record TrackingEventView(Instant eventTime, TrackStatus status, String description, String location) {}

    /** @param estimatedDelivery 承运商预计送达，可空 */
    record PackageTrackingView(
            String packageNo,
            String carrierCode,
            String carrierName,
            String serviceLevel,
            String trackingNo,
            String trackingUrl,
            TrackStatus trackStatus,
            LocalDate estimatedDelivery,
            Instant shippedAt,
            Instant deliveredAt,
            List<Long> itemIds,
            List<TrackingEventView> events) {}

    /**
     * @param consentRequired true = 必须买家明确同意（新日期超过原承诺 30 天或二次延迟），截止前未同意自动取消
     * @param response 买家回复，未回复为空
     * @param respondable 可回复（最新一次、未过截止、未回复）
     */
    record DelayNoticeView(
            String deliveryNo,
            int seq,
            LocalDate originalShipBy,
            LocalDate newShipBy,
            boolean consentRequired,
            Instant consentDeadlineAt,
            Instant sentAt,
            DelayResponse response,
            Instant respondedAt,
            DelayConsent consent,
            boolean respondable) {}

    record RespondDelayCommand(long buyerId, String deliveryNo, int seq, DelayResponse response) {}
}
