package com.yuanyuan.channel.logistics.api;

import com.yuanyuan.common.Money;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * Logistics SPI（履约“物流供应商扩展：Logistics SPI”）的平台侧门面：平台 SPI 计划 M3 起，供应商实现在接入包里（契约 shop-spi-logistics 的 ShippingProvider），
 * 本接口由 channel-logistics 的 ShippingSpiAdapter 实现（一个提供方 code 一个），
 * 由 {@link ChannelLogisticsApi} 按路由选择。放在 api 包是为了与标准 DTO 同处（迭代 2 的 PaymentProvider 在 domain；本 SPI 的入参出参全部是 api DTO，
 * 变更 iteration-3 #12）；履约等模块只调用 ChannelLogisticsApi，不直接调用本接口。地址校验能力沿用 {@link AddressVerifier}。
 */
public interface LogisticsProvider {

    /** 如 "easypost"。 */
    String code();

    LogisticsCapabilities capabilities();

    /** 接入包已加载、连接凭证齐全（不访问外部系统）。 */
    default boolean ready() {
        return true;
    }

    List<ChannelLogisticsApi.RateQuote> quote(ChannelLogisticsApi.ShipmentDraft draft);

    ChannelLogisticsApi.CreateShipmentResult createShipment(ChannelLogisticsApi.CreateShipmentCommand cmd);

    ChannelLogisticsApi.VoidResult voidShipment(String providerShipmentId);

    void subscribeTracking(String carrierCode, String trackingNo);

    List<ChannelLogisticsApi.TrackingEvent> queryTracking(String carrierCode, String trackingNo);

    /** 带手机号后四位的订阅（契约 1.2，cn-#49）；缺省忽略。 */
    default void subscribeTracking(String carrierCode, String trackingNo, String phoneLast4) {
        subscribeTracking(carrierCode, trackingNo);
    }

    /** 带手机号后四位的查询（契约 1.2，cn-#49）；缺省忽略。 */
    default List<ChannelLogisticsApi.TrackingEvent> queryTracking(
            String carrierCode, String trackingNo, String phoneLast4) {
        return queryTracking(carrierCode, trackingNo);
    }

    /**
     * 验签（EasyPost：X-Hmac-Signature，webhook_secret）+ 标准化；测试模式事件（mode = test）在生产环境标 testMode 后由渠道丢弃。
     *
     * @throws com.yuanyuan.common.BizException CHANNEL_LOGISTICS_WEBHOOK_SIGNATURE_INVALID
     */
    TrackingNotification parseWebhook(WebhookRequest request);

    /**
     * 同上，按指定连接验签（统一入口 {@code /webhooks/logistics/{code}/{connectionId}}，平台 SPI 计划 M3）；{@code connectionId} 为空即默认连接。
     * 不认识连接的实现一律按验签失败拒绝。
     *
     * @throws com.yuanyuan.common.BizException CHANNEL_LOGISTICS_WEBHOOK_SIGNATURE_INVALID
     */
    default TrackingNotification parseWebhook(String connectionId, WebhookRequest request) {
        if (connectionId != null) {
            throw new com.yuanyuan.common.BizException(LogisticsError.CHANNEL_LOGISTICS_WEBHOOK_SIGNATURE_INVALID);
        }
        return parseWebhook(request);
    }

    /**
     * 一次请求的全部通知与供应商要求的应答（契约 1.1，cn-#33：快递鸟一次推送多单、要 JSON 应答）；缺省为 {@link #parseWebhook(String, WebhookRequest)}
     * 的一条、不带应答正文。
     *
     * @throws com.yuanyuan.common.BizException CHANNEL_LOGISTICS_WEBHOOK_SIGNATURE_INVALID
     */
    default WebhookBatch parseWebhooks(String connectionId, WebhookRequest request) {
        return new WebhookBatch(List.of(parseWebhook(connectionId, request)), null, null);
    }

    ChannelLogisticsApi.HandoverResult createHandover(List<String> providerShipmentIds);

    /**
     * @param notifications 至少一条
     * @param ackBody 供应商要求的应答正文，为空回平台 JSON 回执
     * @param ackContentType 应答正文的内容类型，为空按 text/plain
     */
    record WebhookBatch(List<TrackingNotification> notifications, String ackBody, String ackContentType) {}

    /** 预计送达（契约 1.4，cn-#126）；缺省不提供。 */
    default Optional<ChannelLogisticsApi.DeliveryTimeView> estimateDeliveryTime(
            ChannelLogisticsApi.DeliveryTimeQuery query) {
        return Optional.empty();
    }

    /** 实际运费（契约 1.4，cn-#126）；缺省不提供。 */
    default Optional<ChannelLogisticsApi.ShippingCostView> queryShippingCost(String carrierCode, String trackingNo) {
        return Optional.empty();
    }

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
