package com.yuanyuan.trade.application.pricing;

import com.yuanyuan.common.model.DeliveryBy;
import com.yuanyuan.common.model.FulfillmentType;
import com.yuanyuan.common.model.ServiceType;
import com.yuanyuan.fulfillment.api.ServiceAppointmentApi;
import com.yuanyuan.pricing.core.ItemType;
import com.yuanyuan.pricing.core.PriceContext;
import com.yuanyuan.pricing.core.PriceLine;
import com.yuanyuan.pricing.core.PriceStep;
import com.yuanyuan.pricing.core.PricingMode;
import com.yuanyuan.pricing.core.StepOrder;
import com.yuanyuan.product.api.OfferInternalApi.OfferSnapshotView;
import com.yuanyuan.product.api.OfferServiceView;
import com.yuanyuan.product.api.OfferStatus;
import com.yuanyuan.trade.api.ReceiverSnapshot;
import com.yuanyuan.trade.domain.PriceWarnings;
import com.yuanyuan.trade.domain.TradeKeys;
import com.yuanyuan.trade.domain.TradePriceContext;
import com.yuanyuan.trade.domain.TradePricingFacts;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import org.springframework.stereotype.Component;

/**
 * 4 SERVICE_LINES（紧接 OFFER_CHECK，迭代 6 切片 6A）：按 offer_service 展开服务子行——INCLUDED 必展开（单价记 0，由 BasePriceStep 判定）、
 * OPTIONAL 按买家勾选；数量跟随主商品行；行键 = 主行键 + ":" + 服务 offer（专题 09 §3）。服务行不占库存，归组跟随主行（SplitPlanner）。
 *
 * <p>校验（CONFIRM / SUBMIT 有地址时）：商家配送的主商品不提供服务、服务 offer 在售、履约服务覆盖（SERVICE_NOT_AVAILABLE），送装一体已选时段（SLOT_REQUIRED）。
 * 均为 SUBMIT 阻断类，SummaryStep 统一拦截。送装一体的主行记入 {@code facts.providerDelivery}，决定 SHIP_MODE 拆单与选仓的服务方覆盖条件。
 */
@Component
public class ServiceLineStep implements PriceStep {

    private final OfferCheckStep offers;
    private final ServiceAppointmentApi appointments;

    ServiceLineStep(OfferCheckStep offers, ServiceAppointmentApi appointments) {
        this.offers = offers;
        this.appointments = appointments;
    }

    @Override
    public int order() {
        return StepOrder.OFFER_CHECK + 1;
    }

    @Override
    public boolean enabledFor(PricingMode mode) {
        return mode != PricingMode.DISPLAY;
    }

    /**
     * 服务行：为每个商品行加上随附（INCLUDED）与买家勾选的服务，作为 SERVICE 行（数量同主行）。服务已不属于该 offer、服务 offer 不在售、
     * 主商品由商家配送或不是实物时提示 SERVICE_NOT_AVAILABLE（提交时拦截）；收货地不在服务覆盖范围也提示。由服务商上门的服务记入
     * providerDelivery，完整计价时还没选时段的提示 SLOT_REQUIRED。
     */
    @Override
    public void apply(PriceContext ctx) {
        TradePriceContext t = TradePriceContext.trade(ctx);
        TradePricingFacts facts = t.facts();
        Map<String, List<Long>> selected = t.input().servicesByLine();
        List<Pending> pending = pendingServices(ctx, facts, selected);
        if (pending.isEmpty()) {
            return;
        }
        fetchServiceOffers(facts, pending);
        ServiceAppointmentApi.CoverageView coverage = coverage(t.input().receiver(), pending);
        boolean full = ctx.mode().full();
        for (Pending p : pending) {
            OfferSnapshotView so = facts.offers.get(p.service().serviceOfferId());
            String key =
                    TradeKeys.serviceLineKey(p.main().lineKey(), p.service().serviceOfferId());
            ServiceType kind = p.service().kind();
            if (so == null
                    || so.offerStatus() != OfferStatus.ON_SHELF
                    || DeliveryBy.fromModes(p.offer().deliveryModes()) == DeliveryBy.SELLER
                    || p.offer().fulfillmentType() != FulfillmentType.PHYSICAL) {
                ctx.warn(PriceWarnings.of(PriceWarnings.SERVICE_NOT_AVAILABLE, key));
                continue;
            }
            ctx.addLine(OfferCheckStep.enrich(serviceLine(key, p), so));
            if (coverage != null && !coverage.covers(kind.name())) {
                ctx.warn(PriceWarnings.of(PriceWarnings.SERVICE_NOT_AVAILABLE, key));
            }
            if (kind.deliveredByProvider()) {
                facts.providerDelivery.put(p.main().lineKey(), kind);
                if (full && !t.input().slotLineKeys().contains(key)) {
                    ctx.warn(PriceWarnings.of(PriceWarnings.SLOT_REQUIRED, key));
                }
            }
        }
    }

    /** 收集要展开的服务（INCLUDED 与买家勾选的），勾选了但已不属于该 offer 的服务提示 SERVICE_NOT_AVAILABLE。 */
    private static List<Pending> pendingServices(
            PriceContext ctx, TradePricingFacts facts, Map<String, List<Long>> selected) {
        List<Pending> pending = new ArrayList<>();
        for (PriceLine l : List.copyOf(ctx.lines())) {
            OfferSnapshotView o = facts.offers.get(l.offerId());
            if (l.itemType() != ItemType.GOODS || o == null || o.services() == null) {
                continue;
            }
            List<Long> chosen = selected == null ? List.of() : selected.getOrDefault(l.lineKey(), List.of());
            for (OfferServiceView s : o.services()) {
                if ("INCLUDED".equals(s.mode()) || chosen.contains(s.serviceOfferId())) {
                    pending.add(new Pending(l, o, s));
                }
            }
            // 勾选了但已不属于该 offer（换规格、服务下架）的服务：提示，提交拦截，由买家取消或重选
            Set<Long> bound =
                    o.services().stream().map(OfferServiceView::serviceOfferId).collect(Collectors.toSet());
            for (Long id : chosen) {
                if (!bound.contains(id)) {
                    ctx.warn(PriceWarnings.of(
                            PriceWarnings.SERVICE_NOT_AVAILABLE, TradeKeys.serviceLineKey(l.lineKey(), id)));
                }
            }
        }
        return pending;
    }

    /** 补取还没有快照的服务 offer。 */
    private void fetchServiceOffers(TradePricingFacts facts, List<Pending> pending) {
        List<Long> missing = pending.stream()
                .map(p -> p.service().serviceOfferId())
                .distinct()
                .filter(id -> !facts.offers.containsKey(id))
                .toList();
        offers.fetch(missing).forEach(v -> facts.offers.put(v.offerId(), v));
    }

    /** 查收货地的履约服务覆盖；没有收货地或邮编时为 null（不校验）。 */
    private ServiceAppointmentApi.CoverageView coverage(ReceiverSnapshot receiver, List<Pending> pending) {
        return receiver == null || receiver.zip() == null
                ? null
                : appointments.checkCoverage(new ServiceAppointmentApi.CoverageQuery(
                        receiver.zip(),
                        receiver.state(),
                        pending.stream()
                                .map(p -> new ServiceAppointmentApi.ServiceNeed(
                                        p.service().kind().name(), p.service().requiredLicenses()))
                                .toList()));
    }

    /** 服务子行：数量跟随主行、挂在主行下。 */
    private static PriceLine serviceLine(String key, Pending p) {
        return new PriceLine(
                key,
                0L,
                0L,
                p.service().serviceOfferId(),
                null,
                ItemType.SERVICE,
                p.main().lineKey(),
                p.service().mode(),
                null,
                null,
                p.main().quantity(),
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                0L);
    }

    private record Pending(PriceLine main, OfferSnapshotView offer, OfferServiceView service) {}
}
