package com.yuanyuan.fulfillment.application;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.yuanyuan.common.Money;
import com.yuanyuan.common.config.FeatureFlags;
import com.yuanyuan.common.config.SysConfig;
import com.yuanyuan.common.site.SiteContext;
import com.yuanyuan.fulfillment.api.DeliveryStatus;
import com.yuanyuan.fulfillment.api.PickupApi;
import com.yuanyuan.fulfillment.infrastructure.DeliveryOrderRow;
import com.yuanyuan.fulfillment.infrastructure.PickupOrderMapper;
import com.yuanyuan.fulfillment.infrastructure.PickupOrderRow;
import com.yuanyuan.merchant.api.MerchantApi;
import com.yuanyuan.merchant.api.MerchantApi.PickupSettings;
import com.yuanyuan.merchant.api.MerchantApi.StoreView;
import com.yuanyuan.merchant.api.OpeningHours;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Service;

/** 可自提门店（变更 cn-#144）。库存是否够由交易按 {@code warehouseId} 向库存预演。 */
@Service
class PickupStores implements PickupApi {

    /** 总开关：关闭后不能再下自提单。 */
    static final String FLAG = "fulfillment.pickup";

    static final String DEFAULT_PREP_MINUTES = "fulfillment.pickup.default-prep-minutes";
    static final String SELF_MAX_AMOUNT = "fulfillment.pickup.self-max-amount";

    private final MerchantApi merchants;
    private final FeatureFlags flags;
    private final SysConfig config;
    private final FulfillmentStore s;
    private final PickupOrderMapper pickups;
    private final StorePlaces places;

    PickupStores(
            MerchantApi merchants,
            FeatureFlags flags,
            SysConfig config,
            FulfillmentStore s,
            PickupOrderMapper pickups,
            StorePlaces places) {
        this.places = places;
        this.s = s;
        this.pickups = pickups;
        this.merchants = merchants;
        this.flags = flags;
        this.config = config;
    }

    @Override
    public List<PickupStore> stores(long sellerId, Instant paidAt) {
        return SiteContext.chinaSite() && flags.isOn(FLAG) ? enabled(sellerId, paidAt) : List.of();
    }

    List<PickupStore> enabled(long sellerId, Instant paidAt) {
        List<PickupStore> out = new ArrayList<>();
        for (StoreView s : merchants.listStores(sellerId, true)) {
            PickupSettings p = s.pickup();
            if (!p.enabled() || p.warehouseId() == null) {
                continue;
            }
            Instant ready = p.readyAt(paidAt, config.getInt(DEFAULT_PREP_MINUTES, 120), ZoneId.of(s.timezone()));
            // 一直停业：没有能备好的时间，不提供
            if (ready == null) {
                continue;
            }
            out.add(new PickupStore(
                    s.id(),
                    s.name(),
                    s.address(),
                    s.city(),
                    s.state(),
                    s.district(),
                    s.regionCode(),
                    s.zip(),
                    s.phone(),
                    hours(p.businessHours()),
                    hours(p.staffedHours()),
                    p.businessHours().closedDates().stream()
                            .sorted()
                            .map(LocalDate::toString)
                            .toList(),
                    p.warehouseId(),
                    ready,
                    p.selfServiceEnabled(),
                    Money.of(config.getString(SELF_MAX_AMOUNT, "500"), SiteContext.currency()),
                    p.note(),
                    p.cancelUntil(ready, ZoneId.of(s.timezone())),
                    places.of(s)));
        }
        return out;
    }

    @Override
    public Map<String, OrderPickup> orders(Collection<String> orderNos) {
        if (orderNos.isEmpty()) {
            return Map.of();
        }
        List<PickupOrderRow> rows = pickups.selectList(
                new QueryWrapper<PickupOrderRow>().in("order_no", orderNos).orderByAsc("id"));
        Map<String, DeliveryOrderRow> deliveries =
                s.deliveriesByNo(rows.stream().map(r -> r.deliveryNo).toList());
        Map<Long, StoreView> stores = new HashMap<>();
        if (!rows.isEmpty()) {
            merchants
                    .getStores(rows.stream().map(r -> r.storeId).distinct().toList())
                    .forEach(st -> stores.put(st.id(), st));
        }
        Map<String, OrderPickup> out = new HashMap<>();
        for (PickupOrderRow po : rows) {
            out.put(
                    po.orderNo,
                    new OrderPickup(
                            po.orderNo,
                            cancelLock(po, deliveries.get(po.deliveryNo), stores.get(po.storeId), s.now()),
                            FulfillmentStore.instant(po.cancelUntil),
                            PickupDesk.UNCOLLECTED.equals(po.handedMethod)));
        }
        return out;
    }

    /** 门店过了预计时间还没备好时重新放开取消；备好后又按截单处理。 */
    static String cancelLock(PickupOrderRow po, DeliveryOrderRow d, StoreView store, Instant now) {
        if (d == null || !PickupDesk.OPEN.contains(d.status)) {
            return null;
        }
        boolean ready = DeliveryStatus.READY_FOR_PICKUP.name().equals(d.status);
        if (ready && po.holdFrom != null && !now.isBefore(PickupDesk.deadline(po, store))) {
            return LOCK_OVERDUE;
        }
        Instant until = FulfillmentStore.instant(po.cancelUntil);
        if (until == null || now.isBefore(until)) {
            return null;
        }
        Instant promised = FulfillmentStore.instant(po.expectedReadyAt);
        return !ready && promised != null && !now.isBefore(promised) ? null : LOCK_CUTOFF;
    }

    static Map<String, List<String>> hours(OpeningHours h) {
        Map<String, List<String>> out = new LinkedHashMap<>();
        h.weekly().forEach((day, ranges) -> {
            if (!ranges.isEmpty()) {
                out.put(
                        day.name(),
                        ranges.stream().map(r -> r.open() + "-" + r.close()).toList());
            }
        });
        return out;
    }
}
