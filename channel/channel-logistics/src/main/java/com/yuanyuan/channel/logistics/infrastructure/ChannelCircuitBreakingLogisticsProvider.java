package com.yuanyuan.channel.logistics.infrastructure;

import com.yuanyuan.channel.logistics.api.ChannelLogisticsApi.CreateShipmentCommand;
import com.yuanyuan.channel.logistics.api.ChannelLogisticsApi.CreateShipmentResult;
import com.yuanyuan.channel.logistics.api.ChannelLogisticsApi.HandoverResult;
import com.yuanyuan.channel.logistics.api.ChannelLogisticsApi.RateQuote;
import com.yuanyuan.channel.logistics.api.ChannelLogisticsApi.ShipmentDraft;
import com.yuanyuan.channel.logistics.api.ChannelLogisticsApi.TrackingEvent;
import com.yuanyuan.channel.logistics.api.ChannelLogisticsApi.VoidResult;
import com.yuanyuan.channel.logistics.api.LogisticsError;
import com.yuanyuan.channel.logistics.api.LogisticsProvider;
import com.yuanyuan.channel.logistics.domain.PurchaseLookup;
import com.yuanyuan.common.BizException;
import com.yuanyuan.common.i18n.MessageText;
import com.yuanyuan.common.resilience.ChannelCircuitBreaker;
import io.micrometer.core.instrument.MeterRegistry;
import java.util.List;
import java.util.Optional;

/**
 * EasyPost 打单熔断（非功能与安全基线 §4，变更 iteration-5 #450）：
 *
 * <ul>
 *   <li><b>经过</b>：quote、createShipment。打开时抛 CHANNEL_LOGISTICS_UNAVAILABLE，与渠道超时同一个错误：履约记 PROVIDER_ERROR，进打单重试与“打单失败”待办。
 *   <li><b>不经过</b>：findPurchased（重试前查上次是否已买到，防重复买面单，结果未知的唯一出路）；downloadLabel、voidShipment、queryTracking、
 *       subscribeTracking、createHandover（基线只要求询价与买面单；这些由任务或人工低频调用，失败各有处理）；webhook 入站。
 * </ul>
 */
public final class ChannelCircuitBreakingLogisticsProvider implements LogisticsProvider, PurchaseLookup {

    private final LogisticsProvider delegate;
    private final PurchaseLookup lookup;
    private final ChannelCircuitBreaker breaker;

    /** 包装后仍是 {@link PurchaseLookup}：ChannelLogisticsService 靠它在重试前查已购。 */
    public <P extends LogisticsProvider & PurchaseLookup> ChannelCircuitBreakingLogisticsProvider(
            P delegate, ChannelCircuitBreaker breaker) {
        this.delegate = delegate;
        this.lookup = delegate;
        this.breaker = breaker;
    }

    /** 计入失败率的只有渠道不可用；被拒（地址、余额、承运商）是业务结果。 */
    public static ChannelCircuitBreaker breaker(ChannelCircuitBreaker.Settings settings, MeterRegistry meters) {
        return new ChannelCircuitBreaker(
                "easypost",
                settings,
                e -> e instanceof BizException b
                        && LogisticsError.CHANNEL_LOGISTICS_UNAVAILABLE.code().equals(b.code()),
                () -> new BizException(
                        LogisticsError.CHANNEL_LOGISTICS_UNAVAILABLE,
                        MessageText.variant(LogisticsError.CHANNEL_LOGISTICS_UNAVAILABLE, "circuitOpen")),
                meters);
    }

    @Override
    public String code() {
        return delegate.code();
    }

    @Override
    public LogisticsCapabilities capabilities() {
        return delegate.capabilities();
    }

    @Override
    public List<RateQuote> quote(ShipmentDraft draft) {
        return breaker.call(() -> delegate.quote(draft));
    }

    @Override
    public CreateShipmentResult createShipment(CreateShipmentCommand cmd) {
        return breaker.call(() -> delegate.createShipment(cmd));
    }

    @Override
    public Optional<CreateShipmentResult> findPurchased(String providerShipmentId) {
        return lookup.findPurchased(providerShipmentId);
    }

    @Override
    public byte[] downloadLabel(String labelUrl) {
        return lookup.downloadLabel(labelUrl);
    }

    @Override
    public VoidResult voidShipment(String providerShipmentId) {
        return delegate.voidShipment(providerShipmentId);
    }

    @Override
    public void subscribeTracking(String carrierCode, String trackingNo) {
        delegate.subscribeTracking(carrierCode, trackingNo);
    }

    @Override
    public List<TrackingEvent> queryTracking(String carrierCode, String trackingNo) {
        return delegate.queryTracking(carrierCode, trackingNo);
    }

    @Override
    public TrackingNotification parseWebhook(WebhookRequest request) {
        return delegate.parseWebhook(request);
    }

    @Override
    public HandoverResult createHandover(List<String> providerShipmentIds) {
        return delegate.createHandover(providerShipmentIds);
    }
}
