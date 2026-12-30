package com.yuanyuan.channel.logistics.application;

import com.yuanyuan.channel.logistics.api.ChannelLogisticsApi.CreateShipmentCommand;
import com.yuanyuan.channel.logistics.api.ChannelLogisticsApi.CreateShipmentResult;
import com.yuanyuan.channel.logistics.api.ChannelLogisticsApi.DeliveryTimeQuery;
import com.yuanyuan.channel.logistics.api.ChannelLogisticsApi.DeliveryTimeView;
import com.yuanyuan.channel.logistics.api.ChannelLogisticsApi.HandoverResult;
import com.yuanyuan.channel.logistics.api.ChannelLogisticsApi.PostalAddress;
import com.yuanyuan.channel.logistics.api.ChannelLogisticsApi.RateQuote;
import com.yuanyuan.channel.logistics.api.ChannelLogisticsApi.ShipmentDraft;
import com.yuanyuan.channel.logistics.api.ChannelLogisticsApi.ShippingCostView;
import com.yuanyuan.channel.logistics.api.ChannelLogisticsApi.TrackingEvent;
import com.yuanyuan.channel.logistics.api.ChannelLogisticsApi.VoidResult;
import com.yuanyuan.channel.logistics.api.LogisticsCapability;
import com.yuanyuan.channel.logistics.api.LogisticsError;
import com.yuanyuan.channel.logistics.api.LogisticsProvider;
import com.yuanyuan.channel.logistics.api.NotificationKind;
import com.yuanyuan.channel.logistics.api.StandardTrackStatus;
import com.yuanyuan.channel.logistics.api.VoidStatus;
import com.yuanyuan.channel.logistics.domain.PurchaseLookup;
import com.yuanyuan.common.BizException;
import com.yuanyuan.common.i18n.MessageText;
import com.yuanyuan.spi.Address;
import com.yuanyuan.spi.BizContext;
import com.yuanyuan.spi.BizIdentity;
import com.yuanyuan.spi.CallContext;
import com.yuanyuan.spi.ProviderDescriptor;
import com.yuanyuan.spi.SpiException;
import com.yuanyuan.spi.logistics.CreateShipmentRequest;
import com.yuanyuan.spi.logistics.DeliveryTimeRequest;
import com.yuanyuan.spi.logistics.HandoverPort;
import com.yuanyuan.spi.logistics.LabelPort;
import com.yuanyuan.spi.logistics.Parcel;
import com.yuanyuan.spi.logistics.PurchasedLabel;
import com.yuanyuan.spi.logistics.RatePort;
import com.yuanyuan.spi.logistics.ShipmentOptions;
import com.yuanyuan.spi.logistics.ShipmentOutcome;
import com.yuanyuan.spi.logistics.ShippingNotification;
import com.yuanyuan.spi.logistics.ShippingParty;
import com.yuanyuan.spi.logistics.ShippingProvider;
import com.yuanyuan.spi.logistics.ShippingReasons;
import com.yuanyuan.spi.logistics.ShippingSettings;
import com.yuanyuan.spi.logistics.TrackingHint;
import com.yuanyuan.spi.logistics.TrackingPort;
import com.yuanyuan.spi.runtime.ProviderCall;
import com.yuanyuan.spi.runtime.SpiInvoker;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.BiFunction;

/**
 * 物流提供方的平台侧适配（平台 SPI 计划 M3）：实现模块内的 {@link LogisticsProvider} 与 {@link PurchaseLookup}，经 {@link SpiInvoker} 调物流接入包
 * （契约 {@link ShippingProvider}），负责平台 DTO 与契约模型互转、下发承运商映射、把 {@link SpiException} 翻译回现有错误码。
 * {@link ChannelLogisticsService} 的先登记后购买、重试前先查已购不变（code 仍是 {@code easypost}，外呼日志与收件箱的键不变）。
 *
 * <ul>
 *   <li>业务身份：门面不带身份（M3-2 方案 A），用站点身份 {@code shop.biz.site-identity}（启动时写入 {@code SiteIdentity}，美国站 {@code vsmall.2c}）；购买以发货单号或售后单号
 *       （{@code cmd.reference()}）作单据号
 *   <li>熔断由契约方法上的 {@code @SpiOperation} 决定：比价与购买经过熔断 {@code easypost}，查已购、下载面单、作废、轨迹、交接、webhook 不经过（与迁移前
 *       {@code ChannelCircuitBreakingLogisticsProvider} 逐项一致）
 *   <li>错误：熔断打开 → CHANNEL_LOGISTICS_UNAVAILABLE（circuitOpen 文案；履约记 PROVIDER_ERROR 进重试与待办）；面单被拒与比价被拒 →
 *       CHANNEL_LOGISTICS_LABEL_REJECTED（details 带 reason 与 providerCode）；webhook 请求非法 → CHANNEL_LOGISTICS_WEBHOOK_SIGNATURE_INVALID；
 *       其余 → CHANNEL_LOGISTICS_UNAVAILABLE
 * </ul>
 */
public final class ShippingSpiAdapter implements LogisticsProvider, PurchaseLookup {

    private static final Class<ShippingProvider> CONTRACT = ShippingProvider.class;

    /** details 里的标记：请求没有发出（熔断打开、并发已满），供应商肯定没有出单。 */
    static final String NOT_SENT = "notSent";

    private final String code;
    private final SpiInvoker invoker;
    private final CarrierMappingSettings mappings;
    private final String siteIdentity;

    public ShippingSpiAdapter(String code, SpiInvoker invoker, CarrierMappingSettings mappings, String siteIdentity) {
        this.code = code;
        this.invoker = invoker;
        this.mappings = mappings;
        this.siteIdentity = siteIdentity;
    }

    @Override
    public String code() {
        return code;
    }

    @Override
    public LogisticsCapabilities capabilities() {
        return call(site(), (p, ctx) -> {
            ProviderDescriptor d = p.descriptor();
            Set<LogisticsCapability> caps = EnumSet.noneOf(LogisticsCapability.class);
            for (LogisticsCapability c : LogisticsCapability.values()) {
                if (d.declares(c.name())) {
                    caps.add(c);
                }
            }
            return new LogisticsCapabilities(Set.copyOf(caps), Set.copyOf(p.carriers()));
        });
    }

    @Override
    public boolean ready() {
        try {
            return target(site()).call((p, ctx) -> p.health(ctx).isUp());
        } catch (SpiException e) {
            return false;
        }
    }

    @Override
    public List<RateQuote> quote(ShipmentDraft draft) {
        return call(
                site(),
                (p, ctx) -> rates(p).quote(ctx, toContract(draft)).stream()
                        .map(q -> new RateQuote(q.rateId(), q.carrierCode(), q.serviceLevel(), q.rate(), q.estDays()))
                        .toList());
    }

    @Override
    public CreateShipmentResult createShipment(CreateShipmentCommand cmd) {
        ShipmentOutcome outcome = call(
                document(cmd.reference()),
                (p, ctx) -> labels(p)
                        .createShipment(
                                ctx,
                                new CreateShipmentRequest(
                                        cmd.idempotencyKey(),
                                        toContract(cmd.draft()),
                                        cmd.rateId(),
                                        cmd.labelFormat(),
                                        cmd.reference())));
        return switch (outcome) {
            case ShipmentOutcome.Purchased bought -> fromContract(bought.label());
            case ShipmentOutcome.Rejected r -> throw rejected(r.reason(), r.providerCode());
        };
    }

    @Override
    public Optional<CreateShipmentResult> findPurchased(String providerShipmentId) {
        return call(site(), (p, ctx) -> labels(p).findPurchased(ctx, providerShipmentId))
                .map(ShippingSpiAdapter::fromContract);
    }

    @Override
    public byte[] downloadLabel(String labelUrl) {
        return call(site(), (p, ctx) -> labels(p).downloadLabel(ctx, labelUrl));
    }

    @Override
    public VoidResult voidShipment(String providerShipmentId) {
        com.yuanyuan.spi.logistics.VoidResult r =
                call(site(), (p, ctx) -> labels(p).voidShipment(ctx, providerShipmentId));
        return new VoidResult(VoidStatus.valueOf(r.status().name()), r.message());
    }

    @Override
    public void subscribeTracking(String carrierCode, String trackingNo) {
        subscribeTracking(carrierCode, trackingNo, null);
    }

    @Override
    public List<TrackingEvent> queryTracking(String carrierCode, String trackingNo) {
        return queryTracking(carrierCode, trackingNo, null);
    }

    /** 带提示的重载（契约 1.2，cn-#49）：只要 1.1 的包走端口缺省方法，忽略提示。 */
    @Override
    public void subscribeTracking(String carrierCode, String trackingNo, String phoneLast4) {
        TrackingHint hint = new TrackingHint(phoneLast4);
        call(site(), (p, ctx) -> {
            tracking(p).subscribe(ctx, carrierCode, trackingNo, hint);
            return null;
        });
    }

    @Override
    public List<TrackingEvent> queryTracking(String carrierCode, String trackingNo, String phoneLast4) {
        TrackingHint hint = new TrackingHint(phoneLast4);
        return call(site(), (p, ctx) -> tracking(p).query(ctx, carrierCode, trackingNo, hint)).stream()
                .map(ShippingSpiAdapter::fromContract)
                .toList();
    }

    @Override
    public TrackingNotification parseWebhook(WebhookRequest request) {
        return parseWebhook(null, request);
    }

    @Override
    public TrackingNotification parseWebhook(String connectionId, WebhookRequest request) {
        return parseWebhooks(connectionId, request).notifications().getFirst();
    }

    /** 契约 1.1（cn-#33）：经 {@code parseAll} 取一次请求的全部通知与应答正文；1.0 的包走契约的缺省实现（一条、无应答正文）。 */
    @Override
    public WebhookBatch parseWebhooks(String connectionId, WebhookRequest request) {
        com.yuanyuan.spi.logistics.WebhookRequest contract =
                new com.yuanyuan.spi.logistics.WebhookRequest(request.headers(), request.body());
        com.yuanyuan.spi.logistics.ParsedWebhook parsed;
        try {
            ProviderCall<ShippingProvider> target = target(site());
            if (connectionId != null) {
                target = target.connection(connectionId);
            }
            parsed = target.call((p, ctx) -> p.webhooks().parseAll(withMapping(ctx), contract));
        } catch (SpiException e) {
            if (e.kind() == SpiException.Kind.INVALID_REQUEST) {
                // 签名不对、未配置密钥、请求体不是事件；不存在的连接也按验签失败拒绝（不暴露连接是否存在）
                throw new BizException(LogisticsError.CHANNEL_LOGISTICS_WEBHOOK_SIGNATURE_INVALID);
            }
            throw translate(e);
        }
        return new WebhookBatch(
                parsed.notifications().stream()
                        .map(ShippingSpiAdapter::notificationFromContract)
                        .toList(),
                parsed.ackBody(),
                parsed.ackContentType());
    }

    private static TrackingNotification notificationFromContract(ShippingNotification n) {
        return new TrackingNotification(
                NotificationKind.valueOf(n.kind().name()),
                n.providerEventId(),
                n.eventType(),
                n.providerShipmentId(),
                n.events().stream().map(ShippingSpiAdapter::fromContract).toList(),
                n.costAdjustment(),
                n.voidStatus() == null
                        ? null
                        : VoidStatus.valueOf(n.voidStatus().name()),
                n.testMode());
    }

    @Override
    public HandoverResult createHandover(List<String> providerShipmentIds) {
        com.yuanyuan.spi.logistics.HandoverResult r =
                call(site(), (p, ctx) -> handover(p).createHandover(ctx, providerShipmentIds));
        return new HandoverResult(r.providerHandoverId(), r.documentUrl());
    }

    @Override
    public Optional<DeliveryTimeView> estimateDeliveryTime(DeliveryTimeQuery q) {
        DeliveryTimeRequest request = new DeliveryTimeRequest(
                new DeliveryTimeRequest.Place(q.fromProvince(), q.fromCity()),
                new DeliveryTimeRequest.Place(q.toProvince(), q.toCity()),
                q.pickupAt(),
                q.weightOz());
        return call(
                        site(),
                        (p, ctx) -> p.deliveryTimes()
                                .orElseThrow(() -> SpiException.unsupported("deliveryTimes"))
                                .estimate(ctx, request))
                .map(t -> new DeliveryTimeView(t.carrierCode(), t.earliest(), t.latest()));
    }

    @Override
    public Optional<ShippingCostView> queryShippingCost(String carrierCode, String trackingNo) {
        return call(
                        site(),
                        (p, ctx) -> p.costs()
                                .orElseThrow(() -> SpiException.unsupported("costs"))
                                .query(ctx, carrierCode, trackingNo))
                .map(c -> new ShippingCostView(c.carrierCode(), c.trackingNo(), c.total(), c.chargedWeightOz()));
    }

    // ---------------------------------------------------------------- 调用与翻译

    private BizContext site() {
        return BizContext.of(siteIdentity);
    }

    private BizContext document(String documentNo) {
        return new BizContext(BizIdentity.of(siteIdentity), Set.of(), documentNo, null);
    }

    private ProviderCall<ShippingProvider> target(BizContext biz) {
        return invoker.provider(CONTRACT, biz).byCode(code);
    }

    private <R> R call(BizContext biz, BiFunction<ShippingProvider, CallContext, R> fn) {
        try {
            return target(biz).call((p, ctx) -> fn.apply(p, withMapping(ctx)));
        } catch (SpiException e) {
            throw translate(e);
        }
    }

    /** 把承运商映射叠进本次调用的参数（M3-1 方案 A）。 */
    private CallContext withMapping(CallContext ctx) {
        Map<String, String> settings = new HashMap<>(ctx.settings());
        settings.put(ShippingSettings.CARRIER_MAPPING, mappings.json(code));
        return new CallContext(
                ctx.biz(),
                ctx.connection(),
                ctx.credentials(),
                ctx.tokens(),
                ctx.budget(),
                settings,
                ctx.deadline(),
                ctx.clock());
    }

    static BizException translate(SpiException e) {
        if (e.notSent()) {
            return new BizException(
                    LogisticsError.CHANNEL_LOGISTICS_UNAVAILABLE,
                    MessageText.variant(LogisticsError.CHANNEL_LOGISTICS_UNAVAILABLE, "circuitOpen"),
                    Map.of(NOT_SENT, true));
        }
        if (e.kind() == SpiException.Kind.BUSINESS_REJECTED && e.reasonCode().isPresent()) {
            String reason = e.reasonCode().get();
            String providerCode = e.getMessage() == null || e.getMessage().equals(reason) ? null : e.getMessage();
            return rejected(reason, providerCode);
        }
        return new BizException(
                LogisticsError.CHANNEL_LOGISTICS_UNAVAILABLE,
                LogisticsError.CHANNEL_LOGISTICS_UNAVAILABLE.defaultMessage(),
                e);
    }

    static BizException rejected(String reason, String providerCode) {
        Map<String, Object> details = new LinkedHashMap<>();
        details.put("reason", reason == null ? ShippingReasons.CARRIER_REJECTED : reason);
        if (providerCode != null) {
            details.put("providerCode", providerCode);
        }
        return new BizException(
                LogisticsError.CHANNEL_LOGISTICS_LABEL_REJECTED,
                LogisticsError.CHANNEL_LOGISTICS_LABEL_REJECTED.defaultMessage(),
                details);
    }

    private static RatePort rates(ShippingProvider p) {
        return p.rates().orElseThrow(() -> SpiException.unsupported("rates"));
    }

    private static LabelPort labels(ShippingProvider p) {
        return p.labels().orElseThrow(() -> SpiException.unsupported("labels"));
    }

    private static TrackingPort tracking(ShippingProvider p) {
        return p.tracking().orElseThrow(() -> SpiException.unsupported("tracking"));
    }

    private static HandoverPort handover(ShippingProvider p) {
        return p.handover().orElseThrow(() -> SpiException.unsupported("handover"));
    }

    // ---------------------------------------------------------------- 模型互转

    static com.yuanyuan.spi.logistics.ShipmentDraft toContract(ShipmentDraft d) {
        if (d == null) {
            return null;
        }
        return new com.yuanyuan.spi.logistics.ShipmentDraft(
                party(d.from()),
                party(d.to()),
                d.parcel() == null
                        ? null
                        : new Parcel(
                                d.parcel().weightOz(),
                                d.parcel().lengthIn(),
                                d.parcel().widthIn(),
                                d.parcel().heightIn(),
                                d.parcel().packagingCode()),
                d.direction() == null
                        ? null
                        : com.yuanyuan.spi.logistics.ShipmentDirection.valueOf(
                                d.direction().name()),
                d.candidateServices(),
                d.options() == null
                        ? null
                        : new ShipmentOptions(
                                d.options().signature(),
                                d.options().insuranceAmount(),
                                d.options().hazmatClass(),
                                d.options().poBox(),
                                d.options().labelRemark(),
                                d.options().courierPickup(),
                                d.options().goodsName()));
    }

    static ShippingParty party(PostalAddress a) {
        if (a == null) {
            return null;
        }
        return new ShippingParty(
                a.name(),
                a.company(),
                new Address(
                        a.street1(),
                        a.street2(),
                        a.city(),
                        a.state(),
                        a.zip(),
                        a.country(),
                        a.district(),
                        a.regionCode()),
                a.phone(),
                a.email(),
                a.residential());
    }

    static CreateShipmentResult fromContract(PurchasedLabel l) {
        return new CreateShipmentResult(
                l.providerShipmentId(),
                l.carrierCode(),
                l.serviceLevel(),
                l.trackingNo(),
                l.labelUrl(),
                l.labelFormat(),
                l.qrCodeUrl(),
                l.postage());
    }

    static TrackingEvent fromContract(com.yuanyuan.spi.logistics.TrackingEvent e) {
        return new TrackingEvent(
                e.carrierCode(),
                e.trackingNo(),
                e.eventTime(),
                StandardTrackStatus.valueOf(e.status().name()),
                e.rawCode(),
                e.description(),
                e.location(),
                e.zip(),
                e.signatureObtained(),
                e.deliveryPhotoAvailable());
    }
}
