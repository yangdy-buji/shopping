package com.yuanyuan.channel.logistics.application;

import com.yuanyuan.channel.logistics.api.ChannelLogisticsApi.PostalAddress;
import com.yuanyuan.channel.logistics.api.InstantDeliveryApi;
import com.yuanyuan.spi.Address;
import com.yuanyuan.spi.BizContext;
import com.yuanyuan.spi.BizIdentity;
import com.yuanyuan.spi.CallContext;
import com.yuanyuan.spi.SpiException;
import com.yuanyuan.spi.instant.CancelInstantOrderRequest;
import com.yuanyuan.spi.instant.CreateInstantOrderRequest;
import com.yuanyuan.spi.instant.DeliveryPort;
import com.yuanyuan.spi.instant.GeoPoint;
import com.yuanyuan.spi.instant.InstantCancelResult;
import com.yuanyuan.spi.instant.InstantDraft;
import com.yuanyuan.spi.instant.InstantItem;
import com.yuanyuan.spi.instant.InstantOrder;
import com.yuanyuan.spi.instant.InstantOrderOutcome;
import com.yuanyuan.spi.instant.InstantParty;
import com.yuanyuan.spi.instant.InstantProvider;
import com.yuanyuan.spi.instant.InstantQuoteRequest;
import com.yuanyuan.spi.instant.InstantQuotes;
import com.yuanyuan.spi.runtime.SpiInvoker;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.function.BiFunction;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

/**
 * {@link InstantDeliveryApi} 的实现（中国站，cn-#170）：经 {@link SpiInvoker} 调即时配送接入包，用站点身份链上 {@code capabilities.instant.providers}
 * 的绑定选服务商；没有绑定（美国站）时一律 UNSUPPORTED。契约模型与 DTO 在这里互转，{@link SpiException} 按分类转成结果，不往外抛。
 */
@Service
class InstantDeliveryService implements InstantDeliveryApi {

    static final String REQUEST_INVALID = "REQUEST_INVALID";

    private static final Logger log = LoggerFactory.getLogger(InstantDeliveryService.class);

    private final SpiInvoker invoker;
    private final String siteIdentity;

    InstantDeliveryService(
            SpiInvoker invoker, @Value("#{T(com.yuanyuan.common.site.SiteIdentity).code()}") String siteIdentity) {
        this.invoker = invoker;
        this.siteIdentity = siteIdentity;
    }

    @Override
    public boolean ready() {
        try {
            return call(null, (p, ctx) -> p.health(ctx).isUp());
        } catch (SpiException e) {
            return false;
        }
    }

    @Override
    public Quotes quote(Parcel parcel, List<String> couriers) {
        InstantQuoteRequest request;
        try {
            request = new InstantQuoteRequest(draft(parcel), couriers);
        } catch (IllegalArgumentException | NullPointerException e) {
            log.warn("instant quote request invalid: {}", e.getMessage());
            return new Quotes(true, List.of(), List.of(new Unavailable(null, REQUEST_INVALID)));
        }
        try {
            InstantQuotes q = call(null, (p, ctx) -> p.deliveries().quote(ctx, request));
            return new Quotes(
                    true,
                    q.quotes().stream()
                            .map(v -> new Quote(v.courier(), v.price(), v.distanceMeters(), v.quoteRef()))
                            .toList(),
                    q.unavailable().stream()
                            .map(v -> new Unavailable(v.courier(), v.reason()))
                            .toList());
        } catch (SpiException e) {
            log.warn("instant quote failed: {}", e.kind());
            return new Quotes(false, List.of(), List.of());
        }
    }

    @Override
    public Dispatched dispatch(DispatchCommand c) {
        CreateInstantOrderRequest request;
        try {
            request = new CreateInstantOrderRequest(
                    c.deliveryNo(), draft(c.parcel()), c.courier(), c.quoteRef(), c.pickupCode(), c.remark());
        } catch (IllegalArgumentException | NullPointerException e) {
            log.warn("instant delivery {} invalid: {}", c.deliveryNo(), e.getMessage());
            return new Dispatched(Dispatched.Result.REJECTED, null, null, REQUEST_INVALID, e.getMessage());
        }
        record Answer(String provider, InstantOrderOutcome outcome) {}
        try {
            Answer a = call(
                    c.deliveryNo(),
                    (p, ctx) -> new Answer(p.descriptor().code(), p.deliveries().create(ctx, request)));
            return switch (a.outcome()) {
                case InstantOrderOutcome.Created ok ->
                    new Dispatched(Dispatched.Result.ACCEPTED, a.provider(), ok.providerOrderNo(), null, null);
                case InstantOrderOutcome.Rejected no -> {
                    log.warn("instant delivery {} rejected: {}", c.deliveryNo(), no.reason());
                    yield new Dispatched(Dispatched.Result.REJECTED, a.provider(), null, no.reason(), no.message());
                }
            };
        } catch (SpiException e) {
            log.warn("instant delivery {} failed: {}", c.deliveryNo(), e.kind());
            return new Dispatched(dispatchResult(e), null, null, reason(e), e.getMessage());
        }
    }

    /** 只有确定没有生效的才允许重试：没发出、限流、鉴权失败；其余可重试类（运行时超时等）说不清有没有叫到骑手，按未知处理。 */
    static Dispatched.Result dispatchResult(SpiException e) {
        if (e.notSent()) {
            return Dispatched.Result.RETRY;
        }
        return switch (e.kind()) {
            case RATE_LIMITED, QUOTA_EXHAUSTED, AUTH_FAILED, ACCOUNT_SUSPENDED -> Dispatched.Result.RETRY;
            case RETRYABLE, UNKNOWN_OUTCOME -> Dispatched.Result.UNKNOWN;
            case UNSUPPORTED -> Dispatched.Result.UNSUPPORTED;
            case INVALID_REQUEST, BUSINESS_REJECTED -> Dispatched.Result.REJECTED;
        };
    }

    private static String reason(SpiException e) {
        return e.reasonCode()
                .orElse(
                        e.kind() == SpiException.Kind.INVALID_REQUEST
                                ? REQUEST_INVALID
                                : e.kind().name());
    }

    @Override
    public Cancelled previewCancel(CancelCommand command) {
        return cancel(command, DeliveryPort::previewCancel);
    }

    @Override
    public Cancelled cancel(CancelCommand command) {
        return cancel(command, DeliveryPort::cancel);
    }

    private interface CancelCall {
        InstantCancelResult apply(DeliveryPort port, CallContext ctx, CancelInstantOrderRequest request);
    }

    private Cancelled cancel(CancelCommand c, CancelCall fn) {
        CancelInstantOrderRequest request = new CancelInstantOrderRequest(
                c.providerOrderNo(),
                CancelInstantOrderRequest.By.valueOf(c.by().name()),
                CancelInstantOrderRequest.Reason.valueOf(c.reason().name()),
                c.note());
        try {
            InstantCancelResult r = call(c.providerOrderNo(), (p, ctx) -> fn.apply(p.deliveries(), ctx, request));
            return new Cancelled(
                    r.cancelled() ? Cancelled.Result.CANCELLED : Cancelled.Result.REFUSED, r.penalty(), r.reason());
        } catch (SpiException e) {
            log.warn("instant delivery cancel of {} failed: {}", c.providerOrderNo(), e.kind());
            return new Cancelled(
                    switch (e.kind()) {
                        case UNSUPPORTED -> Cancelled.Result.UNSUPPORTED;
                        case INVALID_REQUEST, BUSINESS_REJECTED -> Cancelled.Result.REFUSED;
                        default -> Cancelled.Result.UNKNOWN;
                    },
                    null,
                    reason(e));
        }
    }

    @Override
    public Lookup query(String providerOrderNo) {
        try {
            Optional<InstantOrder> o =
                    call(providerOrderNo, (p, ctx) -> p.deliveries().query(ctx, providerOrderNo));
            return o.map(v -> new Lookup(Lookup.Found.FOUND, view(v)))
                    .orElseGet(() -> new Lookup(Lookup.Found.NOT_FOUND, null));
        } catch (SpiException e) {
            log.warn("instant delivery query of {} failed: {}", providerOrderNo, e.kind());
            return new Lookup(
                    e.kind() == SpiException.Kind.UNSUPPORTED ? Lookup.Found.UNSUPPORTED : Lookup.Found.RETRY, null);
        }
    }

    private <R> R call(String documentNo, BiFunction<InstantProvider, CallContext, R> fn) {
        BizContext biz = new BizContext(BizIdentity.of(siteIdentity), Set.of(), documentNo, null);
        return invoker.provider(InstantProvider.class, biz).call(fn);
    }

    // ---------------------------------------------------------------- 模型互转

    static InstantDraft draft(Parcel p) {
        return new InstantDraft(
                party(p.from()),
                party(p.to()),
                p.items().stream()
                        .map(i -> new InstantItem(i.name(), i.quantity(), i.unitPrice()))
                        .toList(),
                p.weightKg(),
                null,
                p.pickupAt(),
                p.storeRef());
    }

    private static InstantParty party(Stop s) {
        PostalAddress a = s.address();
        return new InstantParty(
                a.name(),
                a.phone(),
                new Address(
                        a.street1(),
                        a.street2(),
                        a.city(),
                        a.state(),
                        a.zip(),
                        a.country(),
                        a.district(),
                        a.regionCode()),
                new GeoPoint(s.longitude(), s.latitude()));
    }

    static Delivery view(InstantOrder o) {
        InstantOrder.Rider r = o.rider();
        GeoPoint at = r == null ? null : r.point();
        return new Delivery(
                o.providerOrderNo(),
                o.status() == null ? null : o.status().name(),
                o.courier(),
                r == null
                        ? null
                        : new Rider(
                                r.name(),
                                r.phone(),
                                at == null ? null : at.longitude(),
                                at == null ? null : at.latitude()),
                o.cost(),
                o.penalty(),
                o.reason());
    }
}
