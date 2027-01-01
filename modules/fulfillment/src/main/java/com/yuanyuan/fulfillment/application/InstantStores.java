package com.yuanyuan.fulfillment.application;

import com.yuanyuan.channel.logistics.api.InstantDeliveryApi;
import com.yuanyuan.common.Money;
import com.yuanyuan.common.config.FeatureFlags;
import com.yuanyuan.common.config.SysConfig;
import com.yuanyuan.common.site.SiteContext;
import com.yuanyuan.fulfillment.api.InstantApi;
import com.yuanyuan.merchant.api.MerchantApi;
import com.yuanyuan.merchant.api.MerchantApi.InstantSettings;
import com.yuanyuan.merchant.api.MerchantApi.PickupSettings;
import com.yuanyuan.merchant.api.MerchantApi.StoreView;
import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import org.springframework.stereotype.Service;

/** 能即时配送的门店（变更 cn-#170）。营业时间、发货点与坐标和到店自提共用；库存是否够由交易按 {@code warehouseId} 向库存预演。 */
@Service
class InstantStores implements InstantApi {

    /** 总开关：关闭后不能再下即时配送单。 */
    static final String FLAG = "fulfillment.instant";

    static final String DEFAULT_PREP_MINUTES = "fulfillment.instant.default-prep-minutes";
    static final String MAX_DISTANCE = "fulfillment.instant.max-distance-meters";
    static final String MAX_WEIGHT = "fulfillment.instant.max-weight-kg";
    private static final double EARTH_RADIUS_METERS = 6_371_000;

    private final MerchantApi merchants;
    private final FeatureFlags flags;
    private final SysConfig config;
    private final InstantDeliveryApi couriers;

    InstantStores(MerchantApi merchants, FeatureFlags flags, SysConfig config, InstantDeliveryApi couriers) {
        this.merchants = merchants;
        this.flags = flags;
        this.config = config;
        this.couriers = couriers;
    }

    @Override
    public List<InstantStore> stores(long sellerId, BigDecimal longitude, BigDecimal latitude, Instant paidAt) {
        if (!SiteContext.chinaSite() || !flags.isOn(FLAG) || !couriers.ready()) {
            return List.of();
        }
        List<InstantStore> out = new ArrayList<>();
        for (StoreView s : merchants.listStores(sellerId, true)) {
            PickupSettings p = s.pickup();
            if (s.instant().enabled() && p.warehouseId() != null && p.place().longitude() != null) {
                out.add(store(s, longitude, latitude, paidAt));
            }
        }
        out.sort(Comparator.comparing((InstantStore s) -> s.reason() != null)
                .thenComparing(InstantStore::distanceMeters, Comparator.nullsLast(Comparator.naturalOrder())));
        return out;
    }

    @Override
    public BigDecimal maxWeightKg() {
        return BigDecimal.valueOf(config.getInt(MAX_WEIGHT, 20));
    }

    private InstantStore store(StoreView s, BigDecimal longitude, BigDecimal latitude, Instant paidAt) {
        InstantSettings i = s.instant();
        PickupSettings p = s.pickup();
        Integer meters = longitude == null || latitude == null
                ? null
                : meters(p.place().longitude(), p.place().latitude(), longitude, latitude);
        Money fee = meters == null || meters > config.getInt(MAX_DISTANCE, 10_000)
                ? null
                : i.feeFor(meters).orElse(null);
        Instant ready = readyAt(s, paidAt);
        String reason = meters == null ? NO_LOCATION : fee == null ? OUT_OF_RANGE : ready == null ? STORE_CLOSED : null;
        return new InstantStore(s.id(), s.name(), p.warehouseId(), reason, meters, fee, i.minAmount(), ready);
    }

    /** 从现在起连续营业到备好才算能送：中间隔着打烊就不是“即时”，返回空。 */
    private Instant readyAt(StoreView s, Instant paidAt) {
        Integer own = s.instant().prepMinutes();
        Duration prep = Duration.ofMinutes(own == null ? config.getInt(DEFAULT_PREP_MINUTES, 30) : own);
        Instant ready = s.pickup().businessHours().plusOpenTime(paidAt, prep, ZoneId.of(s.timezone()));
        return paidAt.plus(prep).equals(ready) ? ready : null;
    }

    /** 两点直线距离（米）。两端同为 gcj02，城内误差可忽略；骑行路程更远，由商家分档时自己留余量。 */
    static int meters(BigDecimal lng1, BigDecimal lat1, BigDecimal lng2, BigDecimal lat2) {
        double a1 = Math.toRadians(lat1.doubleValue());
        double a2 = Math.toRadians(lat2.doubleValue());
        double dLat = a2 - a1;
        double dLng = Math.toRadians(lng2.doubleValue() - lng1.doubleValue());
        double h = Math.pow(Math.sin(dLat / 2), 2) + Math.cos(a1) * Math.cos(a2) * Math.pow(Math.sin(dLng / 2), 2);
        return (int) Math.ceil(2 * EARTH_RADIUS_METERS * Math.asin(Math.min(1, Math.sqrt(h))));
    }
}
