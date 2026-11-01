package com.yuanyuan.channel.logistics.api;

import com.yuanyuan.common.Money;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Logistics SPI（履约“物流供应商扩展：Logistics SPI”）：每个供应商一个实现（一期 EasyPost 与本地模拟服务），实现类只在 channel-logistics 内部，
 * 由 {@link ChannelLogisticsApi} 按路由选择。放在 api 包是为了与标准 DTO 同处（迭代 2 的 PaymentProvider 在 domain；本 SPI 的入参出参全部是 api DTO，
 * 变更 iteration-3 #12）；履约等模块只调用 ChannelLogisticsApi，不直接调用本接口。地址校验能力沿用 {@link AddressVerifier}。
 */
public interface LogisticsProvider {

    /** 如 "easypost"。 */
    String code();

    LogisticsCapabilities capabilities();

    List<ChannelLogisticsApi.RateQuote> quote(ChannelLogisticsApi.ShipmentDraft draft);

    ChannelLogisticsApi.CreateShipmentResult createShipment(ChannelLogisticsApi.CreateShipmentCommand cmd);

    ChannelLogisticsApi.VoidResult voidShipment(String providerShipmentId);

    void subscribeTracking(String carrierCode, String trackingNo);

    List<ChannelLogisticsApi.TrackingEvent> queryTracking(String carrierCode, String trackingNo);

    /**
     * 验签（EasyPost：X-Hmac-Signature，webhook_secret）+ 标准化；测试模式事件（mode = test）在生产环境标 testMode 后由渠道丢弃。
     *
     * @throws com.yuanyuan.common.BizException CHANNEL_LOGISTICS_WEBHOOK_SIGNATURE_INVALID
     */
    TrackingNotification parseWebhook(WebhookRequest request);

    ChannelLogisticsApi.HandoverResult createHandover(List<String> providerShipmentIds);

    record LogisticsCapabilities(Set<LogisticsCapability> capabilities, Set<String> carrierCodes) {}

    /** @param headers 名称小写 */
    record WebhookRequest(Map<String, String> headers, byte[] body) {}

    /**
     * @param providerEventId 渠道事件 ID（收件箱去重键）
     * @param costAdjustment 承运商复核补收（COST_ADJUSTMENT），否则为空
     */
    record TrackingNotification(
            NotificationKind kind,
            String providerEventId,
            String eventType,
            String providerShipmentId,
            List<ChannelLogisticsApi.TrackingEvent> events,
            Money costAdjustment,
            VoidStatus voidStatus,
            boolean testMode) {}
}
