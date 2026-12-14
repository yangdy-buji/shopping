package com.yuanyuan.trade.application.checkout;

import com.yuanyuan.common.Money;
import com.yuanyuan.common.model.ServiceType;
import com.yuanyuan.common.site.SiteContext;
import com.yuanyuan.fulfillment.api.ServiceAppointmentApi;
import com.yuanyuan.product.api.OfferInternalApi;
import com.yuanyuan.product.api.OfferInternalApi.OfferSnapshotView;
import com.yuanyuan.product.api.OfferServiceView;
import com.yuanyuan.product.api.PriceQueryApi;
import com.yuanyuan.trade.api.CheckoutApi.CheckoutServiceOption;
import com.yuanyuan.trade.api.CheckoutApi.SlotPickerView;
import com.yuanyuan.trade.api.ReceiverSnapshot;
import com.yuanyuan.trade.domain.CheckoutSession;
import com.yuanyuan.trade.domain.TradeKeys;
import java.time.Clock;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Component;

/**
 * 结算页的服务选项与时段（专题 09 service / slotPicker 组件；迭代 6 切片 6A）：每个主商品行可选服务及是否已选，送装一体的可约时段。
 * 以及会话输入的连带失效（InputNormalizer 的服务部分）：行或服务已不在、地址变了的占用立即释放，不等 15 分钟到期。
 */
@Component
public class CheckoutServices {

    private static final int SLOT_DAYS = 21;

    private final OfferInternalApi offers;
    private final PriceQueryApi prices;
    private final ServiceAppointmentApi appointments;
    private final Clock clock;

    CheckoutServices(OfferInternalApi offers, PriceQueryApi prices, ServiceAppointmentApi appointments, Clock clock) {
        this.offers = offers;
        this.prices = prices;
        this.appointments = appointments;
        this.clock = clock;
    }

    /** 主行的搭配服务（offer 快照）。 */
    List<OfferServiceView> servicesOf(long offerId) {
        List<OfferSnapshotView> v = offers.batchGetOfferSnapshot(List.of(offerId));
        return v.isEmpty() || v.getFirst().services() == null
                ? List.of()
                : v.getFirst().services();
    }

    /** 服务 offer 的当前价（结算页展示；下单价以计价流水线为准）。 */
    Map<Long, Money> servicePrices(List<Long> serviceOfferIds) {
        Map<Long, Money> out = new HashMap<>();
        if (serviceOfferIds.isEmpty()) {
            return out;
        }
        List<PriceQueryApi.OfferQty> q = serviceOfferIds.stream()
                .distinct()
                .map(id -> new PriceQueryApi.OfferQty(id, com.yuanyuan.common.Quantity.ONE))
                .toList();
        prices.getEffectivePrices(new PriceQueryApi.EffectivePriceQuery(q, clock.instant(), null, "WEB", false))
                .forEach(v -> out.put(v.offerId(), v.unitPrice()));
        return out;
    }

    record Views(List<CheckoutServiceOption> options, List<SlotPickerView> pickers) {}

    /**
     * 结算页的服务选项与预约时段：列出各商品行可加的服务（随附的价格为 0、是否已选、收货地是否覆盖），已选且由服务商上门的服务按收货地
     * 给出可约时段（带上已占的时段）。没有收货地时不查覆盖、不出时段。
     */
    Views views(CheckoutSession.Input input, ReceiverSnapshot receiver) {
        List<CheckoutServiceOption> options = new ArrayList<>();
        List<SlotPickerView> pickers = new ArrayList<>();
        if (input.lines().isEmpty()) {
            return new Views(options, pickers);
        }
        List<Long> ids = input.lines().stream()
                .map(CheckoutSession.LineInput::offerId)
                .distinct()
                .toList();
        Map<Long, OfferSnapshotView> snaps = new LinkedHashMap<>();
        offers.batchGetOfferSnapshot(ids).forEach(v -> snaps.put(v.offerId(), v));
        List<Long> svcIds = snaps.values().stream()
                .filter(v -> v.services() != null)
                .flatMap(v -> v.services().stream())
                .map(OfferServiceView::serviceOfferId)
                .toList();
        if (svcIds.isEmpty()) {
            return new Views(options, pickers);
        }
        Map<Long, Money> priceOf = servicePrices(svcIds);
        for (CheckoutSession.LineInput l : input.lines()) {
            OfferSnapshotView o = snaps.get(l.offerId());
            if (o == null || o.services() == null) {
                continue;
            }
            for (OfferServiceView s : o.services()) {
                String key = TradeKeys.serviceLineKey(l.lineKey(), s.serviceOfferId());
                boolean included = "INCLUDED".equals(s.mode());
                boolean selected = included || l.services().contains(s.serviceOfferId());
                boolean covered = receiver == null
                        || receiver.zip() == null
                        || appointments
                                .checkCoverage(new ServiceAppointmentApi.CoverageQuery(
                                        receiver.zip(),
                                        receiver.state(),
                                        List.of(new ServiceAppointmentApi.ServiceNeed(
                                                s.kind().name(), s.requiredLicenses()))))
                                .covers(s.kind().name());
                options.add(new CheckoutServiceOption(
                        l.lineKey(),
                        s.serviceOfferId(),
                        s.kind().name(),
                        s.title(),
                        s.mode(),
                        included ? Money.zero(SiteContext.currency()) : priceOf.get(s.serviceOfferId()),
                        selected,
                        covered,
                        s.kind().deliveredByProvider(),
                        s.exclusiveGroup(),
                        s.includes(),
                        s.excludes(),
                        s.completedServiceRefund()));
                if (selected && s.kind().deliveredByProvider() && receiver != null && receiver.zip() != null) {
                    CheckoutSession.SlotHold h = input.holds().get(key);
                    pickers.add(new SlotPickerView(
                            key,
                            s.title(),
                            appointments.listSlots(new ServiceAppointmentApi.ListSlotsQuery(
                                    receiver.zip(),
                                    receiver.state(),
                                    s.kind().name(),
                                    s.requiredLicenses(),
                                    null,
                                    SLOT_DAYS,
                                    h == null ? null : h.slotId())),
                            h == null ? null : h.slotId(),
                            h == null ? null : h.holdNo()));
                }
            }
        }
        return new Views(options, pickers);
    }

    /**
     * 连带失效：地址变了释放全部占用（换地址时重新校验覆盖，时段按新地址重选）；服务行已不在（删行、取消服务、换规格）的占用释放；
     * 换规格后不再绑定的可选服务去掉。
     */
    CheckoutSession.Input normalize(CheckoutSession.Input before, CheckoutSession.Input after) {
        boolean addressChanged = !java.util.Objects.equals(before.addressId(), after.addressId());
        List<CheckoutSession.LineInput> lines = new ArrayList<>();
        boolean linesChanged = false;
        Map<String, Boolean> live = new HashMap<>();
        for (CheckoutSession.LineInput l : after.lines()) {
            List<OfferServiceView> bound = l.services().isEmpty()
                            && before.line(l.lineKey())
                                    .map(x -> x.offerId() == l.offerId())
                                    .orElse(false)
                            && after.holds().isEmpty()
                    ? List.of()
                    : servicesOf(l.offerId());
            List<Long> kept = l.services().stream()
                    .filter(id -> bound.stream().anyMatch(s -> s.serviceOfferId() == id))
                    .toList();
            if (kept.size() != l.services().size()) {
                linesChanged = true;
                lines.add(l.withServices(kept));
            } else {
                lines.add(l);
            }
            for (OfferServiceView s : bound) {
                if ("INCLUDED".equals(s.mode()) || kept.contains(s.serviceOfferId())) {
                    live.put(
                            TradeKeys.serviceLineKey(l.lineKey(), s.serviceOfferId()),
                            s.kind().deliveredByProvider());
                }
            }
        }
        CheckoutSession.Input out = linesChanged ? after.withLines(lines) : after;
        if (out.holds().isEmpty()) {
            return out;
        }
        Map<String, CheckoutSession.SlotHold> keep = new LinkedHashMap<>();
        for (Map.Entry<String, CheckoutSession.SlotHold> e : out.holds().entrySet()) {
            if (!addressChanged && Boolean.TRUE.equals(live.get(e.getKey()))) {
                keep.put(e.getKey(), e.getValue());
            } else {
                appointments.releaseSlot(e.getValue().holdNo());
            }
        }
        return keep.size() == out.holds().size() ? out : out.withSlotHolds(keep);
    }

    /** 是否送装一体类（需要选时段）。 */
    static boolean requiresSlot(ServiceType kind) {
        return kind.deliveredByProvider();
    }
}
