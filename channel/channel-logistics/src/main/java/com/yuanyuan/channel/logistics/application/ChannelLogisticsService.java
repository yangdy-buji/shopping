package com.yuanyuan.channel.logistics.application;

import com.yuanyuan.channel.logistics.api.ChannelLogisticsApi;
import com.yuanyuan.channel.logistics.api.LogisticsCapability;
import com.yuanyuan.channel.logistics.api.LogisticsError;
import com.yuanyuan.channel.logistics.api.LogisticsProvider;
import com.yuanyuan.channel.logistics.domain.PurchaseLookup;
import com.yuanyuan.channel.logistics.infrastructure.OutboundCallMapper;
import com.yuanyuan.channel.logistics.infrastructure.OutboundCallRow;
import com.yuanyuan.common.BizException;
import com.yuanyuan.common.Money;
import com.yuanyuan.common.id.IdGenerator;
import com.yuanyuan.common.site.SiteContext;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * ChannelLogisticsApi 实现：按 provider 路由到 {@link LogisticsProvider}。本部署启用的提供方是 {@code shop.channel.logistics.providers}
 * （缺省 easypost；中国站 profile cn 为 kdniao,sf，cn-#33、cn-#126），不带 provider 的调用用其中第一个；没启用的 code 按不支持拒绝。
 *
 * <p>购买面单防重复（EasyPost 无 Idempotency-Key，变更 #44）：调用前按 (provider, CREATE_SHIPMENT, idempotencyKey) 登记本次要购买的 Shipment；
 * 已 SUCCEEDED 直接返回登记结果（不再请求供应商）；上次登记的 Shipment 若已买到面单（进程在写回前中断）则返回它，否则购买本次的 Shipment。
 * 日志只存运单号、面单地址与费用，不存地址与姓名。登记与结果各用独立短事务，不包住外部调用。
 */
@Service
class ChannelLogisticsService implements ChannelLogisticsApi {

    static final String CREATE = "CREATE_SHIPMENT";
    private static final JsonMapper JSON = JsonMapper.builder().build();

    private final Map<String, LogisticsProvider> providers = new LinkedHashMap<>();
    private final OutboundCallMapper calls;
    private final IdGenerator ids;
    private final TransactionTemplate tx;
    private final Clock clock;

    private final String defaultProvider;

    /** 提供方声明的能力：不随运行变化，按提供方缓存（不每次都走一次接入包调用）。 */
    private final Map<String, Set<LogisticsCapability>> capabilities = new ConcurrentHashMap<>();

    ChannelLogisticsService(
            List<LogisticsProvider> providers,
            OutboundCallMapper calls,
            IdGenerator ids,
            TransactionTemplate tx,
            Clock clock) {
        this(providers, calls, ids, tx, clock, LogisticsSpiConfiguration.EASYPOST);
    }

    @org.springframework.beans.factory.annotation.Autowired
    ChannelLogisticsService(
            List<LogisticsProvider> providers,
            OutboundCallMapper calls,
            IdGenerator ids,
            TransactionTemplate tx,
            Clock clock,
            @org.springframework.beans.factory.annotation.Value("${shop.channel.logistics.providers:easypost}")
                    String enabled) {
        List<String> codes = LogisticsSpiConfiguration.codes(enabled);
        this.defaultProvider = codes.isEmpty() ? LogisticsSpiConfiguration.EASYPOST : codes.getFirst();
        providers.stream().filter(p -> codes.contains(p.code())).forEach(p -> this.providers.put(p.code(), p));
        this.calls = calls;
        this.ids = ids;
        TransactionTemplate t = new TransactionTemplate(tx.getTransactionManager());
        t.setPropagationBehavior(Propagation.REQUIRES_NEW.value());
        this.tx = t;
        this.clock = clock;
    }

    LogisticsProvider provider(String code) {
        LogisticsProvider p = providers.get(code == null ? defaultProvider : code);
        if (p == null) {
            throw new BizException(LogisticsError.CHANNEL_LOGISTICS_PROVIDER_UNKNOWN);
        }
        return p;
    }

    @Override
    public String siteProvider() {
        return defaultProvider;
    }

    private boolean declares(String provider, LogisticsCapability capability) {
        LogisticsProvider p = provider(provider);
        Set<LogisticsCapability> cached = capabilities.get(p.code());
        if (cached == null) {
            cached = p.capabilities().capabilities();
            capabilities.put(p.code(), cached);
        }
        return cached.contains(capability);
    }

    @Override
    public boolean quotes(String provider) {
        return declares(provider, LogisticsCapability.RATE);
    }

    @Override
    public boolean estimatesDeliveryTime(String provider) {
        return declares(provider, LogisticsCapability.DELIVERY_TIME);
    }

    @Override
    public Optional<DeliveryTimeView> estimateDeliveryTime(String provider, DeliveryTimeQuery query) {
        return estimatesDeliveryTime(provider) ? provider(provider).estimateDeliveryTime(query) : Optional.empty();
    }

    @Override
    public Optional<ShippingCostView> queryShippingCost(String provider, String carrierCode, String trackingNo) {
        return declares(provider, LogisticsCapability.SHIPPING_COST)
                ? provider(provider).queryShippingCost(carrierCode, trackingNo)
                : Optional.empty();
    }

    @Override
    public List<RateQuote> quote(String provider, ShipmentDraft draft) {
        return provider(provider).quote(draft);
    }

    @Override
    public CreateShipmentResult createShipment(String provider, CreateShipmentCommand cmd) {
        LogisticsProvider p = provider(provider);
        String key = cmd.idempotencyKey();
        if (key == null || key.isBlank()) {
            return p.createShipment(cmd);
        }
        OutboundCallRow prior = calls.find(p.code(), CREATE, key);
        if (prior != null && "SUCCEEDED".equals(prior.status) && prior.result != null) {
            return fromJson(prior.result);
        }
        if (prior != null && prior.providerShipmentId != null && p instanceof PurchaseLookup lookup) {
            Optional<CreateShipmentResult> bought = lookup.findPurchased(prior.providerShipmentId);
            if (bought.isPresent()) {
                finish(p.code(), key, bought.get(), "SUCCEEDED", null);
                return bought.get();
            }
        }
        String shipmentId = cmd.rateId() != null && cmd.rateId().contains("|")
                ? cmd.rateId().substring(0, cmd.rateId().indexOf('|'))
                : null;
        tx.executeWithoutResult(s -> calls.upsert(
                ids.nextId(), p.code(), CREATE, key, cmd.reference(), shipmentId, "CREATED", null, null, now()));
        try {
            CreateShipmentResult r = p.createShipment(cmd);
            finish(p.code(), key, r, "SUCCEEDED", null);
            return r;
        } catch (BizException e) {
            tx.executeWithoutResult(
                    s -> calls.finish(p.code(), CREATE, key, shipmentId, "FAILED", null, e.code(), now()));
            throw e;
        }
    }

    private void finish(String provider, String key, CreateShipmentResult r, String status, String error) {
        tx.executeWithoutResult(
                s -> calls.finish(provider, CREATE, key, r.providerShipmentId(), status, toJson(r), error, now()));
    }

    static String toJson(CreateShipmentResult r) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("providerShipmentId", r.providerShipmentId());
        m.put("carrierCode", r.carrierCode());
        m.put("serviceLevel", r.serviceLevel());
        m.put("trackingNo", r.trackingNo());
        m.put("labelUrl", r.labelUrl());
        m.put("labelFormat", r.labelFormat());
        m.put("qrCodeUrl", r.qrCodeUrl());
        m.put("postage", r.postage() == null ? null : r.postage().toPlainString());
        return JSON.writeValueAsString(m);
    }

    static CreateShipmentResult fromJson(String json) {
        JsonNode n = JSON.readTree(json);
        String postage = text(n, "postage");
        return new CreateShipmentResult(
                text(n, "providerShipmentId"),
                text(n, "carrierCode"),
                text(n, "serviceLevel"),
                text(n, "trackingNo"),
                text(n, "labelUrl"),
                text(n, "labelFormat"),
                text(n, "qrCodeUrl"),
                postage == null ? null : Money.of(new BigDecimal(postage), SiteContext.currency()));
    }

    private static String text(JsonNode n, String f) {
        JsonNode v = n.path(f);
        return v.isNull() || v.isMissingNode() ? null : v.asString();
    }

    @Override
    public VoidResult voidShipment(String provider, String providerShipmentId) {
        return provider(provider).voidShipment(providerShipmentId);
    }

    @Override
    public void subscribeTracking(String provider, String carrierCode, String trackingNo) {
        provider(provider).subscribeTracking(carrierCode, trackingNo);
    }

    @Override
    public List<TrackingEvent> queryTracking(String provider, String carrierCode, String trackingNo) {
        return provider(provider).queryTracking(carrierCode, trackingNo);
    }

    @Override
    public void subscribeTracking(String provider, String carrierCode, String trackingNo, String phoneLast4) {
        provider(provider).subscribeTracking(carrierCode, trackingNo, phoneLast4);
    }

    @Override
    public List<TrackingEvent> queryTracking(
            String provider, String carrierCode, String trackingNo, String phoneLast4) {
        return provider(provider).queryTracking(carrierCode, trackingNo, phoneLast4);
    }

    @Override
    public HandoverResult createHandover(String provider, List<String> providerShipmentIds) {
        return provider(provider).createHandover(providerShipmentIds);
    }

    @Override
    public byte[] fetchLabel(String provider, String labelUrl) {
        if (provider(provider) instanceof PurchaseLookup lookup) {
            return lookup.downloadLabel(labelUrl);
        }
        throw new BizException(LogisticsError.CHANNEL_LOGISTICS_UNAVAILABLE);
    }

    private LocalDateTime now() {
        return LocalDateTime.ofInstant(clock.instant(), ZoneOffset.UTC);
    }
}
